// Rivet Firefox relay background page (Firefox MV2 WebExtension).
// Adapted from OpenCode Browse's Firefox relay architecture (anomalyco/browse,
// MIT): loopback-only relay, per-profile pairing token, agent-owned tabs, MAIN
// world scripting and target-tab screenshots. The Rivet relay speaks its own
// JSON request/response protocol over 127.0.0.1.

const P = globalThis.RivetFirefoxProtocol;
const STORAGE_KEY = "rivetFirefoxRelay";
const CONTROL_SCRIPTS = [
  "a,button,input,select,textarea,[role=button]",
];
const READ_DOM_SCRIPT = `(() => {
  const clone = document.documentElement ? document.documentElement.cloneNode(true) : null;
  if (!clone) return JSON.stringify({url:location.href, title:document.title, html:'', refs:[]});
  clone.querySelectorAll('script,style,noscript,svg,template').forEach(n => n.remove());
  const all = Array.from(document.querySelectorAll('a,button,input,select,textarea,[role=button]')).filter(node => {
    const r = node.getBoundingClientRect();
    return r.width || r.height;
  });
  const refs = [];
  for (const node of all) {
    const tag = node.tagName.toLowerCase();
    const label = (node.innerText || node.value || node.getAttribute('aria-label') || node.name || tag).trim().slice(0, 80);
    refs.push({label, tag});
    if (refs.length >= 150) break;
  }
  const out = {url:location.href, title:document.title, html:clone.outerHTML, refs:refs,
    content_type: document.contentType || '',
    w:window.innerWidth || 0, h:window.innerHeight || 0,
    dpr: window.devicePixelRatio || 1, hidden: !!document.hidden,
    visibility_state: document.visibilityState || ''};
  out.html = out.html.slice(0, 160000);
  let body = JSON.stringify(out);
  if (body.length > 270000) { out.html = out.html.slice(0, 120000); body = JSON.stringify(out); }
  return body;
})()`;

const STATUS_PROBE_SCRIPT = `(() => {
  return JSON.stringify({
    nodes: document.querySelectorAll ? document.querySelectorAll('*').length : 0,
    canvas: document.querySelectorAll ? document.querySelectorAll('canvas').length > 0 : false,
    canvas_count: document.querySelectorAll ? document.querySelectorAll('canvas').length : 0,
    hidden: !!document.hidden,
    visibility_state: document.visibilityState || '',
    frame_count: (window.__rivetFrames && window.__rivetFrames.count) || 0,
    last_frame_ms: (window.__rivetFrames && window.__rivetFrames.last) || null,
    since_last_frame_ms: (window.__rivetFrames && window.__rivetFrames.last) ? Math.max(0, Date.now() - window.__rivetFrames.last) : null,
    hook_age_ms: (window.__rivetFrames && window.__rivetFrames.started) ? Math.max(0, Date.now() - window.__rivetFrames.started) : 0,
    frozen: false,
    dpr: window.devicePixelRatio || 1,
    css_width: window.innerWidth || (document.documentElement ? document.documentElement.clientWidth : 0) || 0,
    css_height: window.innerHeight || (document.documentElement ? document.documentElement.clientHeight : 0) || 0
  });
})()`;

let saved = null;
let status = { state: "unpaired", port: null, profile: null, paired: false, lastError: "", agentTabs: 0 };
let socket = null;
let socketMode = null;
let reconnectTimer = null;
let reconnectDelay = 1000;
const queues = new WeakMap();
let stopping = false;
let pendingStatusError = "";
let connectedAt = 0;
let stableTimer = null;
let lastInboundAt = 0;
let lastPingSentAt = 0;
let reconnectScanning = false;
let startup = Promise.resolve();
const agentTabs = new Map();
let activeAgentTabId = null;
const AGENT_TAB_KEY = "rivetAgent";

function clientName() {
  const version = (browser.runtime.getBrowserInfo ? "Firefox" : "Firefox");
  return version;
}

function emitStatus() {
  status.agentTabs = agentTabs.size;
  try {
    browser.runtime.sendMessage({ type: "status.changed", status }).catch(() => {});
  } catch (_) {}
  try {
    if (!browser.browserAction) return;
    const text = status.state === "connected" ? "ON" : status.state === "unpaired" ? "" : "!";
    Promise.resolve(browser.browserAction.setBadgeText({ text })).catch(() => {});
    if (text === "ON") Promise.resolve(browser.browserAction.setBadgeBackgroundColor({ color: "#16a34a" })).catch(() => {});
    if (text === "!") Promise.resolve(browser.browserAction.setBadgeBackgroundColor({ color: "#d97706" })).catch(() => {});
  } catch (_) {}
}

function setStatus(patch) {
  status = Object.assign({}, status, patch, { agentTabs: agentTabs.size });
  emitStatus();
}

async function loadSaved() {
  try {
    const all = await browser.storage.local.get(STORAGE_KEY);
    const value = all && all[STORAGE_KEY];
    if (value && typeof value === "object" && typeof value.token === "string" &&
        typeof value.tokenId === "string" && Number.isInteger(value.port)) {
      saved = value;
      return value;
    }
  } catch (_) {}
  saved = null;
  return null;
}

async function saveToken(value) {
  saved = value;
  await browser.storage.local.set({ [STORAGE_KEY]: value });
}

async function clearToken() {
  saved = null;
  await browser.storage.local.remove(STORAGE_KEY);
}

function closeSocket(reason) {
  if (reconnectTimer !== null) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  if (stableTimer !== null) {
    clearTimeout(stableTimer);
    stableTimer = null;
  }
  const current = socket;
  socket = null;
  socketMode = null;
  if (current) {
    try { current.close(1000, reason || "close"); } catch (_) {}
  }
}

function enqueue(ws, task) {
  const prior = queues.get(ws) || Promise.resolve();
  const next = prior.then(() => {
    if (socket !== ws) return;
    return task();
  }).catch((err) => {
    if (socket === ws) pendingStatusError = String(err && err.message ? err.message : err);
  });
  queues.set(ws, next);
  return next;
}

function scheduleStableReset() {
  if (stableTimer !== null) clearTimeout(stableTimer);
  stableTimer = setTimeout(() => {
    stableTimer = null;
    if (status.state === "connected") reconnectDelay = 1000;
  }, 5000);
}

function scheduleReconnect() {
  if (stopping || !saved || reconnectTimer !== null || reconnectScanning) return;
  const delay = reconnectDelay;
  // The app only keeps its relay alive during active use; recover quickly when it returns.
  reconnectDelay = Math.min(3000, reconnectDelay * 2);
  const jitter = 0.85 + Math.random() * 0.3;
  reconnectTimer = setTimeout(async () => {
    reconnectTimer = null;
    if (stopping || !saved) return;
    reconnectScanning = true;
    let port = null;
    try { port = await findRelayPort(saved.port); } catch (_) { port = null; }
    reconnectScanning = false;
    if (stopping || !saved) return;
    if (port === null) {
      scheduleReconnect();
      return;
    }
    if (port !== saved.port) {
      saved = Object.assign({}, saved, { port });
      try { await browser.storage.local.set({ [STORAGE_KEY]: saved }); } catch (_) {}
    }
    connectToken(port);
  }, Math.max(250, Math.round(delay * jitter)));
}

function connectToken(port) {
  if (stopping || !saved) return;
  if (reconnectTimer !== null) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  closeSocket("reconnect");
  setStatus({ state: "connecting", port, lastError: pendingStatusError });
  const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`);
  socket = ws;
  socketMode = { kind: "token", port, clientNonce: P.randomNonce(), serverNonce: "", keyBytes: null };
  ws.onmessage = (event) => {
    if (socket !== ws) return;
    lastInboundAt = Date.now();
    let kind = "";
    try { kind = JSON.parse(event.data).type || ""; } catch (_) {}
    if (kind === "ping") {
      try { ws.send(JSON.stringify({ type: "pong" })); } catch (_) {}
      return;
    }
    if (kind === "pong") return;
    enqueue(ws, () => handleTokenMessage(ws, event.data));
  };
  ws.onclose = (event) => {
    if (socket !== ws) return;
    socket = null;
    socketMode = null;
    handleClose(event);
  };
  ws.onerror = () => {};
}

async function handleTokenMessage(ws, raw) {
  if (socket !== ws) return;
  let msg;
  try { msg = JSON.parse(raw); } catch (_) { return; }
  if (!msg || typeof msg !== "object") return;
  if (msg.type === "hello") {
    if (msg.protocol !== P.PROTOCOL || typeof msg.nonce !== "string") {
      closeSocket("incompatible");
      setStatus({ state: "unpaired", lastError: "Rivet relay version isn't compatible. Update Rivet." });
      return;
    }
    const mode = socketMode;
    if (!mode || mode.kind !== "token") return;
    if (!saved) {
      closeSocket("unpaired");
      return;
    }
    const keyBytes = await P.keyFromToken(saved.token);
    mode.keyBytes = keyBytes;
    mode.serverNonce = msg.nonce;
    const proof = await P.authProof(keyBytes, mode.clientNonce, msg.nonce);
    ws.send(JSON.stringify({
      type: "auth",
      protocol: P.PROTOCOL,
      tokenId: saved.tokenId,
      clientNonce: mode.clientNonce,
      proof,
      client: clientName(),
    }));
    return;
  }
  if (msg.type === "ready") {
    const mode = socketMode;
    if (!mode || !mode.keyBytes || !saved) return;
    if (msg.protocol !== P.PROTOCOL || typeof msg.proof !== "string") {
      closeSocket("bad-proof");
      return;
    }
    const expected = await P.readyProof(mode.keyBytes, mode.clientNonce, mode.serverNonce);
    if (!P.sameSecret(expected, msg.proof)) {
      await clearToken();
      closeSocket("bad-proof");
      setStatus({ state: "unpaired", paired: false, profile: null, lastError: "Relay verification failed. Pair again from Rivet." });
      return;
    }
    connectedAt = Date.now();
    pendingStatusError = "";
    scheduleStableReset();
    setStatus({ state: "connected", port: mode.port, paired: true, profile: saved.profile || "Firefox", lastError: "" });
    return;
  }
  if (msg.type === "request") {
    void handleRequest(ws, msg);
    return;
  }
  if (msg.type === "ping") {
    ws.send(JSON.stringify({ type: "pong" }));
    return;
  }
  if (msg.type === "error") {
    pendingStatusError = typeof msg.detail === "string" ? msg.detail : "Rivet closed the connection.";
  }
}

function handleClose(event) {
  const code = event && event.code;
  const reason = event && event.reason ? String(event.reason) : "";
  const lived = connectedAt ? Date.now() - connectedAt : 0;
  connectedAt = 0;
  if (stableTimer !== null) { clearTimeout(stableTimer); stableTimer = null; }
  if (code === 4001) {
    setStatus({ state: "disconnected", port: saved ? saved.port : null, paired: Boolean(saved),
      profile: saved ? saved.profile : null, lastError: "Another Firefox window connected to Rivet." });
    reconnectDelay = Math.max(reconnectDelay, 15000);
    if (saved) scheduleReconnect();
    return;
  }
  if (code === 4006) {
    if (saved) {
      clearToken().finally(() => setStatus({
        state: "unpaired", paired: false, profile: null,
        lastError: pendingStatusError || "Pairing was revoked or is invalid. Get a new code from Rivet.",
      }));
      return;
    }
    setStatus({ state: "unpaired", paired: false, profile: null,
      lastError: pendingStatusError || reason || "Pairing failed. Check the code in Rivet and try again." });
    return;
  }
  if (lived >= 5000) reconnectDelay = 1000;
  setStatus({ state: saved ? "disconnected" : "unpaired", port: saved ? saved.port : null,
    paired: Boolean(saved), profile: saved ? saved.profile : null,
    lastError: pendingStatusError || reason || "" });
  if (saved) scheduleReconnect();
}

async function findRelayPort(code) {
  for (const port of P.relayPorts(saved ? saved.port : 19988)) {
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 1500);
      const resp = await fetch(`http://127.0.0.1:${port}/health`, { signal: controller.signal, cache: "no-store" });
      clearTimeout(timer);
      if (!resp.ok) continue;
      const info = await resp.json();
      if (info && info.app === "rivet-firefox-relay" && info.protocol === P.PROTOCOL) return port;
    } catch (_) {}
  }
  return null;
}

function pairWithCode(inputCode) {
  const code = P.normalizePairingCode(inputCode);
  if (!code) return Promise.resolve({ ok: false, error: "Enter the 8-character code shown in Rivet." });
  return new Promise((resolve) => {
    (async () => {
      const port = await findRelayPort(code);
      if (port === null) {
        resolve({ ok: false, error: "Rivet's relay isn't reachable on this phone. Open Rivet, select Firefox, then try again." });
        return;
      }
      closeSocket("pairing");
      pendingStatusError = "";
      setStatus({ state: "connecting", port, lastError: "" });
      const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`);
      socket = ws;
      const mode = { kind: "pair", port, code, clientNonce: P.randomNonce(), settled: false };
      socketMode = mode;
      const finish = (result) => {
        if (mode.settled) return;
        mode.settled = true;
        resolve(result);
      };
      ws.onmessage = (event) => {
        if (socket !== ws) return;
        lastInboundAt = Date.now();
        let kind = "";
        try { kind = JSON.parse(event.data).type || ""; } catch (_) {}
        if (kind === "ping") {
          try { ws.send(JSON.stringify({ type: "pong" })); } catch (_) {}
          return;
        }
        if (kind === "pong") return;
        enqueue(ws, async () => {
          let msg;
          try { msg = JSON.parse(event.data); } catch (_) { return; }
          if (!msg || typeof msg !== "object") return;
          if (msg.type === "hello") {
            if (msg.protocol !== P.PROTOCOL || typeof msg.nonce !== "string") {
              finish({ ok: false, error: "Rivet relay version isn't compatible." });
              closeSocket("incompatible");
              return;
            }
            mode.serverNonce = msg.nonce;
            ws.send(JSON.stringify({
              type: "pair",
              protocol: P.PROTOCOL,
              code: mode.code,
              clientNonce: mode.clientNonce,
              client: clientName(),
            }));
            return;
          }
          if (msg.type === "paired") {
            if (msg.protocol !== P.PROTOCOL || typeof msg.token !== "string" ||
                typeof msg.tokenId !== "string" || typeof msg.proof !== "string" ||
                typeof msg.serverNonce !== "string") {
              finish({ ok: false, error: "Rivet sent an invalid pairing reply." });
              closeSocket("bad-pair");
              return;
            }
            const keyBytes = await P.keyFromToken(msg.token);
            const expected = await P.pairedProof(keyBytes, mode.clientNonce, msg.serverNonce);
            if (!P.sameSecret(expected, msg.proof)) {
              finish({ ok: false, error: "Pairing verification failed. Try a new code from Rivet." });
              closeSocket("bad-proof");
              return;
            }
            mode.keyBytes = keyBytes;
            mode.serverNonce = msg.serverNonce;
            await saveToken({
              token: msg.token,
              tokenId: msg.tokenId,
              port,
              profile: typeof msg.client === "string" && msg.client ? msg.client : "Firefox",
            });
            socketMode = { kind: "token", port, clientNonce: P.randomNonce(), serverNonce: "", keyBytes: null };
            socketMode.keyBytes = keyBytes;
            socketMode.serverNonce = msg.serverNonce;
            reconnectDelay = 1000;
            connectedAt = Date.now();
            scheduleStableReset();
            setStatus({ state: "connected", port, paired: true, profile: saved.profile, lastError: "" });
            finish({ ok: true });
            return;
          }
          if (msg.type === "error") {
            const detail = typeof msg.detail === "string" ? msg.detail : "Pairing failed. Check the code in Rivet and try again.";
            finish({ ok: false, error: detail });
            return;
          }
        });
      };
      ws.onclose = (event) => {
        if (socket !== ws) return;
        const wasPairing = socketMode && socketMode.kind === "pair" && !socketMode.settled;
        socket = null;
        socketMode = null;
        if (wasPairing) {
          const detail = pendingStatusError || (event && event.code === 4006
            ? "That code is wrong, used, or expired. Get a new code from Rivet."
            : "Couldn't pair with Rivet. Check that Firefox relay is on in Rivet.");
          setStatus({ state: saved ? "disconnected" : "unpaired", paired: Boolean(saved), profile: saved ? saved.profile : null, lastError: detail });
          finish({ ok: false, error: detail });
          if (saved) scheduleReconnect();
          return;
        }
        handleClose(event);
      };
      ws.onerror = () => {};
    })();
  });
}

async function unpair() {
  stopping = true;
  const current = socket;
  if (current && current.readyState === WebSocket.OPEN) {
    try { current.send(JSON.stringify({ type: "unpair" })); } catch (_) {}
    await new Promise((resolve) => setTimeout(resolve, 80));
  }
  closeSocket("unpair");
  await clearToken();
  setStatus({ state: "unpaired", paired: false, profile: null, port: null, lastError: "" });
  stopping = false;
}

async function reconnectNow() {
  if (!saved || stopping) return;
  pendingStatusError = "";
  reconnectDelay = 1000;
  if (reconnectTimer !== null) { clearTimeout(reconnectTimer); reconnectTimer = null; }
  closeSocket("reconnect");
  let port = null;
  try { port = await findRelayPort(saved.port); } catch (_) { port = null; }
  if (port === null) {
    setStatus({ state: "disconnected", port: saved.port, paired: true,
      profile: saved.profile || "Firefox", lastError: "Rivet's relay isn't reachable yet. Is Rivet open?" });
    scheduleReconnect();
    return;
  }
  if (port !== saved.port) {
    saved = Object.assign({}, saved, { port });
    try { await browser.storage.local.set({ [STORAGE_KEY]: saved }); } catch (_) {}
  }
  connectToken(port);
}

async function reconnect() {
  if (!saved) return { ok: false, error: "Not paired yet." };
  await reconnectNow();
  return { ok: true };
}

function fail(code, detail) {
  throw { code, detail };
}

function requireAgentTab(tabId) {
  const id = tabId === undefined || tabId === null ? activeAgentTabId : tabId;
  if (!Number.isInteger(id) || !agentTabs.has(id)) {
    fail("browser_not_open", "Open a page with browser_open before using browser tools.");
  }
  return id;
}

function pickActiveTab() {
  if (activeAgentTabId !== null && agentTabs.has(activeAgentTabId)) return activeAgentTabId;
  const ids = Array.from(agentTabs.keys());
  activeAgentTabId = ids.length ? ids[ids.length - 1] : null;
  return activeAgentTabId;
}

async function markAgentTab(tabId) {
  try {
    if (browser.sessions && browser.sessions.setTabValue) {
      await browser.sessions.setTabValue(tabId, AGENT_TAB_KEY, true);
    }
  } catch (_) {}
}

async function reconcileAgentTabs() {
  try {
    if (!browser.tabs || !browser.tabs.query) return;
    const tabs = await browser.tabs.query({});
    for (const tab of tabs) {
      if (!Number.isInteger(tab.id)) continue;
      let ours = false;
      try {
        if (browser.sessions && browser.sessions.getTabValue) {
          ours = (await browser.sessions.getTabValue(tab.id, AGENT_TAB_KEY)) === true;
        }
      } catch (_) {}
      if (ours) agentTabs.set(tab.id, { createdAt: Date.now() });
    }
    pickActiveTab();
    emitStatus();
  } catch (_) {}
}

async function createAgentTab() {
  const tab = await browser.tabs.create({ url: "about:blank", active: false });
  if (!tab || !Number.isInteger(tab.id)) fail("browser_load_failed", "Firefox didn't create a tab.");
  await markAgentTab(tab.id);
  agentTabs.set(tab.id, { createdAt: Date.now() });
  activeAgentTabId = tab.id;
  emitStatus();
  return tab.id;
}

async function runScript(tabId, source) {
  try {
    if (!browser.scripting || typeof browser.scripting.executeScript !== "function") {
      fail("browser_firefox_unsupported", "Update Firefox to 140 or later to use the Rivet extension.");
    }
    const results = await browser.scripting.executeScript({
      target: { tabId },
      world: "MAIN",
      func: (code) => (0, eval)(code),
      args: [source],
    });
    if (!results || !results.length) return "null";
    const value = results[0].result;
    if (value === undefined || value === null) return "null";
    return typeof value === "string" ? value : JSON.stringify(value);
  } catch (err) {
    if (err && err.code) throw err;
    fail("browser_eval_failed", String(err && err.message ? err.message : err));
  }
}

function waitForLoad(tabId, url, timeoutMs) {
  return new Promise((resolve) => {
    let settled = false;
    let navStarted = false;
    let timer = null;
    const webNav = browser.webNavigation;
    const hasNav = Boolean(webNav && webNav.onCommitted && webNav.onErrorOccurred);
    const finish = (ok, detail) => {
      if (settled) return;
      settled = true;
      if (timer !== null) clearTimeout(timer);
      browser.tabs.onUpdated.removeListener(onUpdated);
      if (hasNav) {
        try {
          webNav.onCommitted.removeListener(onCommitted);
          webNav.onErrorOccurred.removeListener(onError);
        } catch (_) {}
      }
      resolve({ ok, detail });
    };
    const check = async () => {
      try {
        const tab = await browser.tabs.get(tabId);
        if (!tab) return finish(false, "tab_closed");
        if (tab.status === "complete" && tab.url && tab.url !== "about:blank" &&
            (navStarted || tab.url === url)) finish(true, "");
      } catch (_) { finish(false, "tab_closed"); }
    };
    const onUpdated = (id, changeInfo) => {
      if (id !== tabId) return;
      if (changeInfo.status === "loading") navStarted = true;
      if (changeInfo.status === "complete") check();
    };
    const onCommitted = (details) => {
      if (details.tabId === tabId && details.frameId === 0) navStarted = true;
    };
    const onError = (details) => {
      if (details.tabId === tabId && details.frameId === 0) finish(false, details.error || "load_error");
    };
    browser.tabs.onUpdated.addListener(onUpdated);
    if (hasNav) {
      webNav.onCommitted.addListener(onCommitted);
      webNav.onErrorOccurred.addListener(onError);
    }
    timer = setTimeout(() => finish(false, "timeout"), timeoutMs);
  });
}

function safeHttpUrl(raw) {
  if (typeof raw !== "string" || !raw) fail("browser_invalid_url", "browser_open needs a valid URL.");
  let parsed;
  try { parsed = new URL(raw); } catch (_) { fail("browser_invalid_url", "browser_open needs a valid URL."); }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    fail("browser_invalid_url", "Firefox only opens HTTP or HTTPS pages.");
  }
  return parsed.href;
}

async function openUrl(url, newTab, timeoutMs) {
  const target = safeHttpUrl(url);
  let tabId;
  if (newTab) tabId = await createAgentTab();
  else {
    tabId = pickActiveTab();
    if (tabId === null) tabId = await createAgentTab();
  }
  const loading = waitForLoad(tabId, target, timeoutMs);
  try {
    await browser.tabs.update(tabId, { url: target });
  } catch (err) {
    fail("browser_load_failed", "Firefox couldn't start loading that page.");
  }
  const loaded = await loading;
  if (!loaded.ok) {
    if (loaded.detail === "timeout") fail("browser_load_failed", "Firefox didn't finish loading that page in time.");
    fail("browser_load_failed", "Firefox couldn't load that page. Check the address or connection.");
  }
  let tab;
  try { tab = await browser.tabs.get(tabId); } catch (_) { tab = null; }
  let dom = null;
  try {
    const raw = await runScript(tabId, READ_DOM_SCRIPT);
    dom = JSON.parse(raw);
  } catch (_) { dom = null; }
  if (!dom) dom = { url: tab ? tab.url || target : target, title: tab ? tab.title || "" : "", html: "", refs: [], w: 0, h: 0, dpr: 1 };
  const dpr = dom.dpr || 1;
  const width = Math.round((dom.w || 0) * dpr);
  const height = Math.round((dom.h || 0) * dpr);
  return {
    url: dom.url || (tab && tab.url) || target,
    title: dom.title || (tab && tab.title) || "",
    notice: "ready",
    private_page: false,
    dom,
    viewport: { width, height },
  };
}

async function tabInfo(tabId) {
  try {
    const tab = await browser.tabs.get(tabId);
    return { url: tab.url || "", title: tab.title || "", loading: tab.status === "loading" };
  } catch (_) {
    return { url: "", title: "", loading: false };
  }
}

async function statusResult() {
  const tabId = pickActiveTab();
  if (tabId === null) {
    return {
      alive: false, healthy: false, relay_alive: true, url: "", title: "", loading: false,
      private_page: false, tab_count: 0, tabs: [], viewport: { width: 0, height: 0 },
    };
  }
  const info = await tabInfo(tabId);
  let pageProbe = null;
  try {
    const raw = await runScript(tabId, STATUS_PROBE_SCRIPT);
    pageProbe = JSON.parse(raw);
  } catch (_) { pageProbe = null; }
  const cssW = pageProbe && pageProbe.css_width ? pageProbe.css_width : 0;
  const cssH = pageProbe && pageProbe.css_height ? pageProbe.css_height : 0;
  const dpr = pageProbe && pageProbe.dpr ? pageProbe.dpr : 1;
  const tabs = [];
  for (const id of Array.from(agentTabs.keys())) {
    try {
      const tab = await browser.tabs.get(id);
      tabs.push({ id, title: tab.title || "", url: tab.url || "", active: id === activeAgentTabId });
    } catch (_) {
      agentTabs.delete(id);
      if (activeAgentTabId === id) activeAgentTabId = null;
    }
  }
  const out = {
    alive: true, healthy: !info.loading,
    url: info.url, title: info.title, loading: info.loading, private_page: false,
    tab_count: agentTabs.size, tabs,
    viewport: { width: Math.round(cssW * dpr), height: Math.round(cssH * dpr) },
  };
  if (pageProbe) out.page_probe = pageProbe;
  return out;
}

function keyDefinitions() {
  const map = {};
  for (let i = 0; i < 26; i++) {
    const upper = String.fromCharCode(65 + i);
    map[29 + i] = { key: upper, code: "Key" + upper };
  }
  for (let i = 0; i < 10; i++) map[7 + i] = { key: String(i), code: "Digit" + i };
  Object.assign(map, {
    19: { key: "ArrowUp", code: "ArrowUp" },
    20: { key: "ArrowDown", code: "ArrowDown" },
    21: { key: "ArrowLeft", code: "ArrowLeft" },
    22: { key: "ArrowRight", code: "ArrowRight" },
    66: { key: "Enter", code: "Enter" },
    111: { key: "Escape", code: "Escape" },
    61: { key: "Tab", code: "Tab" },
    67: { key: "Backspace", code: "Backspace" },
    112: { key: "Delete", code: "Delete" },
    124: { key: "Insert", code: "Insert" },
    3: { key: "Home", code: "Home" },
    123: { key: "End", code: "End" },
    92: { key: "PageUp", code: "PageUp" },
    93: { key: "PageDown", code: "PageDown" },
    62: { key: " ", code: "Space" },
    55: { key: ",", code: "Comma" },
    56: { key: ".", code: "Period" },
    76: { key: "/", code: "Slash" },
    74: { key: ";", code: "Semicolon" },
    75: { key: "'", code: "Quote" },
    69: { key: "-", code: "Minus" },
    70: { key: "=", code: "Equal" },
    71: { key: "[", code: "BracketLeft" },
    72: { key: "]", code: "BracketRight" },
    73: { key: "\\", code: "Backslash" },
    68: { key: "`", code: "Backquote" },
  });
  for (let n = 1; n <= 12; n++) map[130 + n] = { key: "F" + n, code: "F" + n };
  return map;
}

function keyScript(args) {
  const spec = keyDefinitions()[args.key_code] || { key: String(args.key_code || ""), code: "" };
  const meta = args.meta_state || 0;
  const action = args.action || "press";
  const selector = args.selector || "";
  return `(function(){
    var key=${JSON.stringify(spec.key)}, code=${JSON.stringify(spec.code)};
    var meta=${meta};
    var action=${JSON.stringify(action)};
    var target=null;
    var sel=${JSON.stringify(selector)};
    if (sel) {
      try {
        var ref=/^#(\\d+)$/.exec(sel);
        target=ref ? document.querySelectorAll('a,button,input,select,textarea,[role=button]')[Number(ref[1])-1] : document.querySelector(sel);
      } catch(_) {}
    }
    if (!target) target=document.activeElement || document.body;
    try { if (target && target.focus) target.focus(); } catch(_) {}
    var init={key:key, code:code, keyCode:${JSON.stringify(args.key_code || 0)}, which:${JSON.stringify(args.key_code || 0)},
      shiftKey:Boolean(meta & 1), altKey:Boolean(meta & 2), ctrlKey:Boolean(meta & 4096), metaKey:Boolean(meta & 65536),
      bubbles:true, cancelable:true, composed:true};
    function fire(type){ (target || document).dispatchEvent(new KeyboardEvent(type, init)); }
    if (action === 'press' || action === 'down') fire('keydown');
    if (action === 'press' && key === 'Tab') {
      try {
        var all=Array.from(document.querySelectorAll('a,button,input,select,textarea,[tabindex]')).filter(function(e){ return !e.disabled && e.tabIndex >= 0; });
        var i=all.indexOf(document.activeElement);
        var next=all[(i + (init.shiftKey ? -1 : 1) + all.length) % all.length];
        if (next) next.focus();
      } catch(_){}
    }
    if (action === 'press' && key === 'Enter' && target && target.form && target.tagName === 'INPUT') {
      try { if (typeof target.form.requestSubmit === 'function') target.form.requestSubmit(); } catch(_){}
    }
    if (action === 'press' || action === 'up') fire('keyup');
    return JSON.stringify({ok:true, url:location.href, title:document.title});
  })()`;
}

function swipeScript(args) {
  const x1 = args.x1 == null ? 500 : args.x1;
  const y1 = args.y1 == null ? 800 : args.y1;
  const x2 = args.x2 == null ? 500 : args.x2;
  const y2 = args.y2 == null ? 200 : args.y2;
  return `(function(){
    var x1=${x1}, y1=${y1}, x2=${x2}, y2=${y2};
    var vw=window.innerWidth || 1, vh=window.innerHeight || 1;
    var sx=vw*x1/1000, sy=vh*y1/1000, ex=vw*x2/1000, ey=vh*y2/1000;
    var el=document.elementFromPoint(sx, sy) || document.body;
    function pointer(type, x, y){
      try { el.dispatchEvent(new PointerEvent(type, {pointerId:1, pointerType:'touch', isPrimary:true,
        clientX:x, clientY:y, bubbles:true, cancelable:true, composed:true, buttons: type === 'pointerup' ? 0 : 1})); } catch(_){}
    }
    pointer('pointerdown', sx, sy);
    for (var i=1; i<=4; i++) pointer('pointermove', sx + (ex-sx)*i/4, sy + (ey-sy)*i/4);
    pointer('pointerup', ex, ey);
    var dy = (y1 - y2) * vh / 1000;
    if (Math.abs(y1 - y2) >= Math.abs(x1 - x2)) window.scrollBy(0, dy);
    else window.scrollBy((x1 - x2) * vw / 1000, 0);
    return JSON.stringify({swiped:true, url:location.href});
  })()`;
}

async function closeAgentTab(tabId) {
  if (!agentTabs.has(tabId)) return;
  agentTabs.delete(tabId);
  if (activeAgentTabId === tabId) activeAgentTabId = null;
  pickActiveTab();
  try { await browser.tabs.remove(tabId); } catch (_) {}
  emitStatus();
}

async function closeAllAgentTabs() {
  const ids = Array.from(agentTabs.keys());
  agentTabs.clear();
  activeAgentTabId = null;
  for (const id of ids) {
    try { await browser.tabs.remove(id); } catch (_) {}
  }
  emitStatus();
}

async function clearPageStorage(tabId) {
  if (tabId === null) return;
  try {
    await runScript(tabId, `(function(){
      try { localStorage.clear(); sessionStorage.clear(); } catch(_) {}
      try { document.cookie.split(';').forEach(function(c){ document.cookie = c.replace(/^ +/, '').replace(/=.*/, '=;expires=' + new Date(0).toUTCString() + ';path=/'); }); } catch(_) {}
      return JSON.stringify({cleared:true});
    })()`);
  } catch (_) {}
}

async function handleRequest(ws, msg) {
  const id = msg.id;
  const method = typeof msg.method === "string" ? msg.method : "";
  const params = msg.params && typeof msg.params === "object" && !Array.isArray(msg.params) ? msg.params : {};
  const send = (payload) => {
    if (socket !== ws) return;
    try { ws.send(JSON.stringify(Object.assign({ type: "response", id }, payload))); } catch (_) {}
  };
  try {
    if (Number.isFinite(Number(msg.deadline_ms)) && Date.now() > Number(msg.deadline_ms)) {
      fail("browser_tool_timeout", "The request expired before Firefox could run it. Check the page before retrying.");
    }
    let result;
    if (method === "status") {
      result = await statusResult();
    } else if (method === "open") {
      const timeout = Math.min(60000, Math.max(3000, Number(params.timeout_ms) || 25000));
      result = await openUrl(params.url, Boolean(params.new_tab), timeout);
    } else if (method === "script") {
      const tabId = requireAgentTab();
      const source = typeof params.script === "string" ? params.script : "";
      if (!source) fail("invalid_arguments", "script is required.");
      const raw = await runScript(tabId, source);
      result = { result: raw };
    } else if (method === "back") {
      const tabId = requireAgentTab();
      if (typeof browser.tabs.goBack === "function") {
        try { await browser.tabs.goBack(tabId); } catch (_) {
          await runScript(tabId, "(function(){ history.back(); return 'true'; })()");
        }
      } else {
        await runScript(tabId, "(function(){ history.back(); return 'true'; })()");
      }
      await new Promise((r) => setTimeout(r, 120));
      const info = await tabInfo(tabId);
      result = { url: info.url, title: info.title };
    } else if (method === "key") {
      const tabId = requireAgentTab();
      const raw = await runScript(tabId, keyScript(params));
      const parsed = JSON.parse(raw || "{}");
      result = { ok: true, url: parsed.url || "", title: parsed.title || "" };
    } else if (method === "swipe") {
      const tabId = requireAgentTab();
      const raw = await runScript(tabId, swipeScript(params));
      const parsed = JSON.parse(raw || "{}");
      result = { swiped: true, url: parsed.url || "" };
    } else if (method === "shot") {
      const tabId = requireAgentTab();
      let dataUrl = null;
      if (typeof browser.tabs.captureTab === "function") {
        try { dataUrl = await browser.tabs.captureTab(tabId, { format: "png" }); } catch (_) {}
      }
      if (!dataUrl) {
        try {
          const tab = await browser.tabs.get(tabId);
          await browser.tabs.update(tabId, { active: true });
          dataUrl = await browser.tabs.captureVisibleTab(tab.windowId, { format: "png" });
        } catch (_) {}
      }
      if (!dataUrl || typeof dataUrl !== "string") {
        fail("browser_screenshot_blocked", "Firefox couldn't capture the agent tab.");
      }
      const comma = dataUrl.indexOf(",");
      let width = 0;
      let height = 0;
      try {
        const raw = await runScript(tabId, STATUS_PROBE_SCRIPT);
        const probe = JSON.parse(raw || "{}");
        width = Math.round((probe.css_width || 0) * (probe.dpr || 1));
        height = Math.round((probe.css_height || 0) * (probe.dpr || 1));
      } catch (_) {}
      result = { data: comma >= 0 ? dataUrl.slice(comma + 1) : dataUrl, width, height, format: "png" };
    } else if (method === "reset") {
      const reopen = params.reopen !== false;
      const clear = Boolean(params.clear_storage);
      let previousUrl = "";
      const current = pickActiveTab();
      if (current !== null) previousUrl = (await tabInfo(current)).url;
      if (clear) await clearPageStorage(current);
      await closeAllAgentTabs();
      let viewport = { width: 0, height: 0 };
      let url = "";
      let title = "";
      if (reopen && previousUrl && /^https?:/i.test(previousUrl)) {
        const opened = await openUrl(previousUrl, true, 25000);
        url = opened.url;
        title = opened.title;
        viewport = opened.viewport;
      }
      result = { alive: true, url, title, viewport };
    } else if (method === "close") {
      await closeAllAgentTabs();
      result = { closed: true };
    } else if (method === "tabs.list") {
      const tabs = [];
      for (const id of Array.from(agentTabs.keys())) {
        try {
          const tab = await browser.tabs.get(id);
          tabs.push({ id, title: tab.title || "", url: tab.url || "", active: id === activeAgentTabId });
        } catch (_) {
          agentTabs.delete(id);
          if (activeAgentTabId === id) activeAgentTabId = null;
        }
      }
      result = { tabs };
    } else if (method === "tabs.open") {
      const tabId = await createAgentTab();
      const info = await tabInfo(tabId);
      result = { id: tabId, title: info.title, url: info.url, active: true };
    } else if (method === "tabs.close") {
      const requested = Number.isInteger(params.tabId) ? params.tabId : activeAgentTabId;
      if (!Number.isInteger(requested) || !agentTabs.has(requested)) {
        fail("browser_target", "That tab isn't an agent tab.");
      }
      await closeAgentTab(requested);
      result = { closed: true };
    } else {
      fail("browser_firefox_unsupported", "Unknown Firefox relay method: " + method);
    }
    send({ ok: true, result });
  } catch (err) {
    const code = err && typeof err.code === "string" ? err.code : "browser_error";
    const detail = err && typeof err.detail === "string"
      ? err.detail
      : String(err && err.message ? err.message : "The Firefox action failed.");
    send({ ok: false, error: code, detail });
  }
}

browser.tabs.onRemoved.addListener((tabId) => {
  if (!agentTabs.has(tabId)) return;
  agentTabs.delete(tabId);
  if (activeAgentTabId === tabId) activeAgentTabId = null;
  pickActiveTab();
  emitStatus();
});

browser.runtime.onMessage.addListener((msg) => {
  if (!msg || typeof msg !== "object") return undefined;
  if (msg.type === "status.get") return startup.then(() => status);
  if (msg.type === "pair") return pairWithCode(msg.code);
  if (msg.type === "unpair") return unpair().then(() => status);
  if (msg.type === "reconnect") return reconnect().then(() => status);
  return undefined;
});

try {
  if (browser.runtime.onStartup) browser.runtime.onStartup.addListener(() => {
    if (saved && status.state !== "connected") { reconnectDelay = 1000; reconnectNow(); }
  });
  if (browser.runtime.onInstalled) browser.runtime.onInstalled.addListener(() => {
    if (saved && status.state !== "connected") { reconnectDelay = 1000; reconnectNow(); }
  });
} catch (_) {}
if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
  window.addEventListener("online", () => {
    if (saved && status.state !== "connected") { reconnectDelay = 1000; reconnectNow(); }
  });
}

setInterval(() => {
  if (socket && socket.readyState === WebSocket.OPEN) {
    const now = Date.now();
    if (now - lastInboundAt > 35000) {
      const stale = socket;
      try { stale.close(4000, "stale connection"); } catch (_) {}
    } else if (now - lastPingSentAt > 15000) {
      lastPingSentAt = now;
      try { socket.send(JSON.stringify({ type: "ping" })); } catch (_) {}
    }
  } else if (!socket && saved && !stopping && reconnectTimer === null) {
    scheduleReconnect();
  }
}, 10000);

startup = (async () => {
  await reconcileAgentTabs();
  const stored = await loadSaved();
  if (stored) {
    lastInboundAt = Date.now();
    setStatus({ state: "disconnected", port: stored.port, profile: stored.profile || "Firefox", paired: true, lastError: "" });
    connectToken(stored.port);
  } else {
    setStatus({ state: "unpaired", paired: false, profile: null, port: null, lastError: "" });
  }
})();

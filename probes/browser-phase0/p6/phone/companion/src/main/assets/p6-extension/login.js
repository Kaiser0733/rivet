// Protected witness only. No agent commands, transport of raw marker/account values,
// login click, submit, screenshot, or page-content callback. The companion independently
// matches this disposable fixture digest to the authenticated origin's latest issuance.
(() => {
  "use strict";
  const addr = "http://127.0.0.1:8765";
  const route = /^\/p6\/([0-9a-f]{16})\/marker$/.exec(location.pathname);
  if (window !== top || location.origin !== addr || !route || location.href !== addr + location.pathname)
    return;
  const initial = location.href;
  let gone = false;
  addEventListener("pagehide", () => { gone = true; }, {once:true});

  const elements = node => Array.from(node.children);
  const names = node => elements(node).map(el => el.tagName).join(" ");
  const attributes = (el, entries = []) => el.attributes.length === entries.length &&
    entries.every(([k,v]) => el.getAttribute(k) === v);
  const whitespace = n => n.nodeType === Node.TEXT_NODE && /^\s*$/.test(n.nodeValue);
  const container = n => Array.from(n.childNodes).every(x => x.nodeType === Node.ELEMENT_NODE || whitespace(x));
  const leaf = el => Array.from(el.childNodes).every(n => n.nodeType === Node.TEXT_NODE);
  const visible = el => el.checkVisibility({visibilityProperty:true, opacityProperty:true}) &&
    el.getClientRects().length !== 0;
  function line(el) {
    if (!leaf(el) || !visible(el)) return null;
    const rendered=el.innerText;
    return rendered === el.textContent ? rendered : null;
  }

  function page() {
    if (gone || location.href !== initial || document.contentType !== "text/html") return null;
    const html = document.documentElement, head = document.head, body = document.body;
    if (!html || !head || !body || !document.doctype || document.doctype.name !== "html" ||
        document.doctype.publicId || document.doctype.systemId ||
        !Array.from(document.childNodes).every(x => x === html || x === document.doctype || whitespace(x)) ||
        names(html) !== "HEAD BODY" || !attributes(html,[["lang","en"]]) || !container(html) ||
        names(head) !== "META META TITLE" || !attributes(head) || !container(head) ||
        names(body) !== "MAIN" || !attributes(body) || !container(body)) return null;
    const [charset,viewport,title] = elements(head), main = body.firstElementChild;
    if (!attributes(charset,[["charset","utf-8"]]) ||
        !attributes(viewport,[["name","viewport"],["content","width=device-width,initial-scale=1"]]) ||
        !attributes(title) || !leaf(title) || !attributes(main) || !container(main) || !visible(main)) return null;
    const tags = names(main), [h, account, marker] = elements(main);
    if (!h || !attributes(h)) return null;
    if (tags === "H1" && h.tagName === "H1" && title.textContent === "Signed out" && line(h) === "Signed out")
      return {signedOut:true, verified:false};
    if (tags !== "H1 P P" || title.textContent !== "Signed in" || line(h) !== "Signed in" ||
        !attributes(account,[["id","account"]]) || !attributes(marker,[["id","marker"]])) return null;
    const a = line(account), m = line(marker);
    if (typeof a !== "string" || a.length !== 16 || !/^fixture-[0-9a-f]{8}$/.test(a) ||
        typeof m !== "string" || m.length !== 12 || !/^[0-9a-f]{12}$/.test(m)) return null;
    return {signedOut:false, verified:true,
      input:"p6-phone-marker/v1\n" + route[1] + "\n" + a + "\n" + m};
  }
  function witness(message) {
    if (!gone && location.href === initial) browser.runtime.connectNative("p6login").postMessage(message);
  }
  async function runWitness() {
    const observation = page();
    if (!observation) return;
    if (observation.signedOut) {
      witness({kind:"auth", signedOut:true, verified:false});
    } else {
      const raw = new TextEncoder().encode(observation.input);
      try {
        const hash = await crypto.subtle.digest("SHA-256", raw);
        // The async digest cannot emit an earlier document's witness after navigation,
        // deletion, visibility change, or account/marker replacement.
        const present = page();
        if (!present || present.input !== observation.input) return;
        const proof = Array.from(new Uint8Array(hash),x => x.toString(16).padStart(2,"0")).join("");
        witness({kind:"auth", signedOut:false, verified:true, proof});
      } finally {
        raw.fill(0);
      }
    }
  }
  // No raw page error, no failed partial witness, and no retry.
  runWitness().catch(() => {});
})();

"use strict";

const $ = (id) => document.getElementById(id);
const labels = {
  connected: "Connected to Rivet",
  connecting: "Connecting…",
  disconnected: "Disconnected",
  unpaired: "Not paired",
};

function formatCode(value) {
  const clean = String(value || "").toUpperCase().replace(/[^0-9A-Z]/g, "")
    .replace(/[IL]/g, "1").replace(/O/g, "0").slice(0, 8);
  return clean.length > 4 ? clean.slice(0, 4) + "-" + clean.slice(4) : clean;
}

function render(status) {
  status = status || {};
  const state = status.state || "unpaired";
  const connected = state === "connected";
  const paired = Boolean(status.paired);
  const statusNode = $("status");
  statusNode.textContent = labels[state] || state;
  statusNode.className = "status" + (connected ? " ok" : state === "unpaired" ? "" : " warn");
  const error = status.lastError || "";
  $("error").textContent = error;
  $("error").hidden = !error;
  $("pairCard").hidden = connected || paired;
  $("connectedCard").hidden = !connected && !paired;
  $("offlineCard").hidden = !(state === "disconnected" || state === "connecting") || paired;
  $("profile").textContent = status.profile ? "Profile: " + status.profile : "";
  $("tabs").textContent = "Agent tabs: " + (status.agentTabs ?? 0);
  $("pair").disabled = state === "connecting";
}

async function refresh() {
  try {
    const status = await browser.runtime.sendMessage({ type: "status.get" });
    render(status);
  } catch (_) {
    render({ state: "disconnected", paired: false, lastError: "Couldn't reach the extension background page." });
  }
}

function busy(on) {
  for (const id of ["pair", "unpair", "reconnect", "retry"]) $(id).disabled = on;
}

$("code").addEventListener("input", (event) => {
  const formatted = formatCode(event.target.value);
  event.target.value = formatted;
});

$("code").addEventListener("keydown", (event) => {
  if (event.key === "Enter") $("pair").click();
});

$("pair").addEventListener("click", async () => {
  const code = formatCode($("code").value);
  if (code.replace("-", "").length !== 8) {
    render({ state: "unpaired", paired: false, lastError: "Enter the 8-character code shown in Rivet." });
    return;
  }
  busy(true);
  try {
    const result = await browser.runtime.sendMessage({ type: "pair", code });
    if (!result || !result.ok) {
      render({ state: "unpaired", paired: false, lastError: (result && result.error) || "Pairing failed." });
      return;
    }
    $("code").value = "";
    await refresh();
  } catch (error) {
    render({ state: "unpaired", paired: false, lastError: String(error && error.message || error) });
  } finally {
    busy(false);
  }
});

$("unpair").addEventListener("click", async () => {
  busy(true);
  try {
    await browser.runtime.sendMessage({ type: "unpair" });
    await refresh();
  } finally {
    busy(false);
  }
});

$("reconnect").addEventListener("click", async () => {
  busy(true);
  try {
    const result = await browser.runtime.sendMessage({ type: "reconnect" });
    if (result && result.ok === false) {
      render({ state: "disconnected", paired: true, lastError: result.error || "Reconnect failed." });
    } else {
      await refresh();
    }
  } finally {
    busy(false);
  }
});

$("retry").addEventListener("click", () => refresh());

browser.runtime.onMessage.addListener((msg) => {
  if (msg && msg.type === "status.changed") render(msg.status);
});

refresh();

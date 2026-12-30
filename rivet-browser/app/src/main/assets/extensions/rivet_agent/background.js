// Native messaging host for the agent bridge. Messages are request ids plus script strings.
const NATIVE_APP = "rivetBrowserAgent";

async function activeTabId() {
    let tabs = await browser.tabs.query({ active: true, currentWindow: true });
    if (!tabs.length) tabs = await browser.tabs.query({ active: true });
    if (!tabs.length) {
        const all = await browser.tabs.query({});
        if (all.length === 1) tabs = all;
    }
    const tab = tabs[0];
    if (!tab || tab.id === undefined) throw new Error("no_active_tab");
    return tab.id;
}

async function runOnTab(msg) {
    const tabId = await activeTabId();
    if (msg.mainWorld && browser.scripting && browser.scripting.executeScript) {
        // Gecko's scripting API injects a function, not a code string.
        const results = await browser.scripting.executeScript({
            target: { tabId: tabId },
            world: "MAIN",
            func: source => (0, eval)(source),
            args: [msg.script],
        });
        return results && results.length ? results[0].result : null;
    }
    const results = await browser.tabs.executeScript(tabId, {
        code: msg.script,
        runAt: "document_end",
    });
    return results && results.length ? results[0] : null;
}

let reconnectTimer = null;
function scheduleReconnect() {
    if (reconnectTimer !== null) return;
    reconnectTimer = setTimeout(() => {
        reconnectTimer = null;
        connect();
    }, 1000);
}

function connect() {
    let port;
    try {
        port = browser.runtime.connectNative(NATIVE_APP);
    } catch (_) {
        scheduleReconnect();
        return;
    }

    port.onMessage.addListener(async (msg) => {
        if (!msg || typeof msg.id !== "number" || typeof msg.script !== "string") return;
        try {
            const value = await runOnTab(msg);
            port.postMessage({ id: msg.id, ok: true, value: value === undefined ? null : value });
        } catch (err) {
            const kind = err && err.message === "no_active_tab" ? "no_active_tab" : "script_failed";
            port.postMessage({ id: msg.id, ok: false, error: kind });
        }
    });

    port.onDisconnect.addListener(scheduleReconnect);
}

connect();

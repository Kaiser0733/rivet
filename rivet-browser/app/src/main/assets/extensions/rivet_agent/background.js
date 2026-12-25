// Native messaging host for the agent bridge. Messages are request ids plus script strings.
const NATIVE_APP = "rivetBrowserAgent";

async function runOnActiveTab(code) {
    let tabs = await browser.tabs.query({ active: true, currentWindow: true });
    if (!tabs.length) tabs = await browser.tabs.query({ active: true });
    const tab = tabs[0];
    if (!tab || tab.id === undefined) throw new Error("no active tab");
    const results = await browser.tabs.executeScript(tab.id, {
        code: code,
        runAt: "document_idle",
    });
    return results && results.length ? results[0] : null;
}

function connect() {
    let port;
    try {
        port = browser.runtime.connectNative(NATIVE_APP);
    } catch (_) {
        setTimeout(connect, 1000);
        return;
    }

    port.onMessage.addListener(async (msg) => {
        if (!msg || typeof msg.id !== "number" || typeof msg.script !== "string") return;
        try {
            const value = await runOnActiveTab(msg.script);
            port.postMessage({ id: msg.id, ok: true, value: value === undefined ? null : value });
        } catch (err) {
            port.postMessage({ id: msg.id, ok: false, error: "script_failed" });
        }
    });

    port.onDisconnect.addListener(() => setTimeout(connect, 1000));
}

connect();

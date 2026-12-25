// Native messaging host for the agent bridge. Messages are request ids plus script strings.
const NATIVE_APP = "rivetBrowserAgent";

async function activeTabId() {
    let tabs = await browser.tabs.query({ active: true, currentWindow: true });
    if (!tabs.length) tabs = await browser.tabs.query({ active: true });
    const tab = tabs[0];
    if (!tab || tab.id === undefined) throw new Error("no active tab");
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
            const value = await runOnTab(msg);
            port.postMessage({ id: msg.id, ok: true, value: value === undefined ? null : value });
        } catch (err) {
            port.postMessage({ id: msg.id, ok: false, error: "script_failed" });
        }
    });

    port.onDisconnect.addListener(() => setTimeout(connect, 1000));
}

connect();

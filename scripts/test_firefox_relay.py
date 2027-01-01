import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parent.parent
EXT = ROOT / "firefox-extension"
APP = ROOT / "app/src/main/java/com/kaiser/rivet/browser"


class FirefoxRelayExtensionTest(unittest.TestCase):
    def test_manifest_is_a_firefox_webextension_with_a_working_popup(self):
        manifest = json.loads((EXT / "manifest.json").read_text())
        self.assertEqual(manifest["manifest_version"], 2)
        self.assertEqual(manifest["version"], "1.0.2")
        self.assertEqual(manifest["options_ui"], {"page": "popup.html", "open_in_tab": True})
        gecko = manifest["browser_specific_settings"]["gecko"]
        self.assertEqual(gecko["id"], "rivet-firefox@kaiser.rivet")
        self.assertGreaterEqual(float(gecko["strict_min_version"]), 140.0)
        self.assertIn("websiteContent", gecko["data_collection_permissions"]["required"])
        self.assertEqual(manifest["browser_action"]["default_popup"], "popup.html")
        for key in ("16", "32", "48", "128"):
            self.assertTrue((EXT / manifest["icons"][key]).is_file(), key)
            self.assertGreater((EXT / manifest["icons"][key]).stat().st_size, 100)
        self.assertEqual(manifest["background"]["scripts"], ["protocol.js", "background.js"])
        for name in ("popup.html", "popup.js", "popup.css"):
            self.assertTrue((EXT / name).is_file(), name)
        self.assertNotIn("browsingData", manifest["permissions"])
        self.assertIn("<all_urls>", manifest["permissions"])
        self.assertIn("scripting", manifest["permissions"])
        self.assertIn("sessions", manifest["permissions"])

    def test_extension_only_talks_to_loopback_and_keeps_tokens_out_of_urls(self):
        background = (EXT / "background.js").read_text()
        browser = (EXT / "protocol.js").read_text()
        self.assertIn("ws://127.0.0.1:${port}/ws", background)
        self.assertIn("http://127.0.0.1:${port}/health", background)
        self.assertNotIn("ws://localhost", background)
        self.assertNotIn("token=", background.lower())
        self.assertNotIn("?code=", background.lower())
        self.assertNotIn("#code=", background.lower())
        self.assertIn("world: \"MAIN\"", background)
        self.assertIn("captureVisibleTab", background)
        self.assertIn("captureTab", background)
        for method in ("tabs.list", "tabs.open", "tabs.close", "status", "open", "script", "shot", "close", "reset"):
            self.assertIn('"' + method + '"', background)
        self.assertIn("rivet-firefox-pairing-v1", browser)
        self.assertIn("content_type: document.contentType", background)
        self.assertIn("alive: false, healthy: false, relay_alive: true", background)
        self.assertIn("CROCKFORD", browser)
        self.assertIn("authProof", browser)
        self.assertIn("pairedProof", browser)
        self.assertIn("readyProof", browser)
        self.assertNotIn("console.log", background)

    def test_server_is_loopback_only_and_matches_the_extension_proof_context(self):
        manifest = json.loads((EXT / "manifest.json").read_text())
        server = (APP / "FirefoxRelayServer.kt").read_text()
        protocol = (APP / "FirefoxRelayProtocol.kt").read_text()
        self.assertIn('InetAddress.getByName("127.0.0.1")', server)
        self.assertIn("ws://", (EXT / "background.js").read_text())
        self.assertIn("Sec-WebSocket-Accept", server)
        self.assertIn("moz-extension://", server)
        self.assertIn("4006", server)
        self.assertIn("rivet-firefox-pairing-v1", protocol)
        service = (APP / "FirefoxRelayService.kt").read_text()
        self.assertIn("startForeground", service)
        self.assertIn("FOREGROUND_SERVICE_TYPE_SPECIAL_USE", service)
        store = (APP / "FirefoxRelayStore.kt").read_text()
        self.assertIn("derived HMAC key", store)
        self.assertIn("val key: String", store)
        self.assertNotRegex(store, r"\bval token\b")
        settings = (ROOT / "app/src/main/java/com/kaiser/rivet/ui/provider/BrowserSettings.kt").read_text()
        self.assertIn('"Use Firefox"', settings)
        self.assertNotIn("Use Rivet Browser", settings)
        self.assertIn("Revoke pairing", settings)
        self.assertIn("Extensions → Rivet Firefox Relay → Options", settings)
        packaging = (ROOT / "scripts/package_firefox_extension.py").read_text()
        self.assertIn('manifest.json', packaging)
        self.assertIn('rivet-firefox-relay-{version}.xpi', packaging)


    def test_extension_recovers_background_restart_network_change_and_bad_state(self):
        background = (EXT / "background.js").read_text()
        self.assertIn("function enqueue(ws, task)", background)
        self.assertIn("if (socket !== ws) return;", background)
        self.assertIn("if (Number.isFinite(Number(msg.deadline_ms))", background)
        self.assertIn("findRelayPort(saved.port)", background)
        self.assertIn("Math.random() * 0.3", background)
        self.assertIn("reconnectNow", background)
        self.assertIn("window.addEventListener(\"online\"", background)
        self.assertIn("browser.runtime.onStartup", background)
        self.assertIn("reconcileAgentTabs", background)
        self.assertIn("setTabValue", background)
        self.assertIn("getTabValue", background)
        self.assertIn("lastInboundAt", background)
        self.assertIn('type: "unpair"', background)
        self.assertIn("startup = (async () =>", background)
        self.assertIn("if (msg.type === \"status.get\") return startup.then(() => status)", background)
        self.assertIn("browser.sessions && browser.sessions.setTabValue", background)
        self.assertIn("const webNav = browser.webNavigation", background)
        self.assertIn("if (hasNav) {", background)
        self.assertIn("active: false", background)
        self.assertIn("if (clear) await clearPageStorage(current);", background)
        self.assertNotIn('previousUrl = (await tabInfo(current)).url;\n      if (current !== null) await runScript', background)

    def test_server_heartbeats_revisions_and_safe_retry(self):
        server = (APP / "FirefoxRelayServer.kt").read_text()
        self.assertIn("val revision: Long = 0L", server)
        self.assertIn("stateRevision", server)
        self.assertIn("heartbeatLoop()", server)
        self.assertIn("lastInboundAt", server)
        self.assertIn("CLOSE_TIMEOUT", server)
        self.assertIn("RETRY_SAFE", server)
        self.assertIn("deadline_ms", server)
        self.assertIn('"unpair" -> handleUnpairFromExtension', server)
        self.assertIn("nextStateLocked()", server)
        manager = (APP / "FirefoxRelayManager.kt").read_text()
        self.assertIn("if (server !== source) return", manager)
        self.assertIn("value.revision < _state.value.revision", manager)
        service = (APP / "FirefoxRelayService.kt").read_text()
        self.assertIn("relayNotificationText", service)
        self.assertIn("START_STICKY", service)
        self.assertIn("firefoxSelected()", service)
        link = (APP / "FirefoxRelayLink.kt").read_text()
        self.assertIn("runInterruptible", link)
        app = (ROOT / "app/src/main/java/com/kaiser/rivet/RivetApplication.kt").read_text()
        self.assertIn("FirefoxRelayManager.ensureStarted", app)

    def test_firefox_runner_paces_actions_and_stops_captcha_loops(self):
        runner = (APP / "FirefoxRelayRunner.kt").read_text()
        self.assertIn("private val pacer: FirefoxRelayPacer", runner)
        self.assertIn("rejectCaptchaPage()", runner)
        self.assertIn("pacer.beforeAction()", runner)
        self.assertGreaterEqual(runner.count("pacer.beforeAction()"), 8)
        pacer = (APP / "FirefoxRelayPacer.kt").read_text()
        self.assertIn("browser_rate_limited", pacer)
        self.assertIn("minGapMs", pacer)
        policy = (APP / "BrowserSearchPolicy.kt").read_text()
        self.assertIn("open the page in Firefox and complete it yourself", policy)
        scripts = (APP / "BrowserDomScripts.kt").read_text()
        self.assertIn("content_type: document.contentType", scripts)


if __name__ == "__main__":
    unittest.main()

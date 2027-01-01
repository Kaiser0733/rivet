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
        self.assertEqual(manifest["version"], "1.0.1")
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
        self.assertIn(f"rivet-firefox-relay-{manifest['version']}.xpi", packaging)


if __name__ == "__main__":
    unittest.main()

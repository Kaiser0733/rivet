from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "app/src/qualified/java/com/kaiser/rivet/browser/companion/engine/GeckoBrowserEngine.kt"
DELEGATES = ROOT / "app/src/qualified/java/com/kaiser/rivet/browser/companion/engine/GeckoBrowserDelegates.kt"
FINGERPRINT = ROOT / "app/src/qualified/java/com/kaiser/rivet/browser/companion/engine/GeckoFingerprint.kt"


class BotFlagPortTest(unittest.TestCase):
    def test_companion_explicitly_sets_mobile_ua_viewport_and_cookies(self):
        source = FINGERPRINT.read_text()
        self.assertIn("USER_AGENT_GECKOVIEW_MOBILE", source)
        self.assertIn("USER_AGENT_MODE_MOBILE", source)
        self.assertIn("VIEWPORT_MODE_MOBILE", source)
        self.assertIn("userAgentOverride(userAgent())", source)
        self.assertIn("ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS", source)
        self.assertIn("cookiePurging(false)", source)
        self.assertIn("webdriver", source)
        self.assertIn("hardwareConcurrency", source)
        self.assertIn("maxTouchPoints", source)

    def test_engine_uses_fingerprint_settings_and_loads_script_after_navigation(self):
        engine = ENGINE.read_text()
        self.assertIn("GeckoFingerprint.contentBlocking()", engine)
        self.assertIn("GeckoFingerprint.locales()", engine)
        self.assertIn("GeckoSession(GeckoFingerprint.sessionSettings())", engine)
        self.assertGreaterEqual(engine.count("GeckoSession(GeckoFingerprint.sessionSettings())"), 2)
        self.assertIn("GeckoFingerprint.script()", engine)
        delegates = DELEGATES.read_text()
        self.assertIn("private val afterLoad: () -> Unit = {}", delegates)
        self.assertIn("if (success) afterLoad()", delegates)


if __name__ == "__main__":
    unittest.main()

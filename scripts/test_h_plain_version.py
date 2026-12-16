from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main'
BROWSER = ROOT / 'rivet-browser/app/src/main'


class PlainVersionJiTTest(unittest.TestCase):
    def test_settings_and_updater_use_the_plain_version(self):
        settings = (MAIN / 'java/com/kaiser/rivet/ui/provider/SettingsScreen.kt').read_text()
        self.assertFalse('test_build_id' in settings)
        self.assertIn('versionSummary = versionName,', settings)
        self.assertIn('versionName = versionName,', settings)
        self.assertIn('UpdatesSection(versionName)', settings)
        self.assertFalse('"Test bridge"' in settings)
        labels = (MAIN / 'res/values/strings.xml').read_text()
        self.assertTrue('>Check connection<' in labels)

    def test_no_browser_badge_or_stage_overlay_survives(self):
        browser = (BROWSER / 'java/com/kaiser/rivet/browser/companion/BrowserChrome.kt').read_text()
        self.assertFalse('test_build_id' in browser)
        for app in (MAIN, BROWSER):
            self.assertFalse((app / 'res/values/build_id.xml').exists())
        self.assertFalse((ROOT / 'docs/qa/h-test-label.py').exists())
        self.assertNotIn('manifest-gradle', (ROOT / 'docs/qa/h-main-ui.md').read_text())


if __name__ == '__main__':
    unittest.main()

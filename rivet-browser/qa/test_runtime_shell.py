from pathlib import Path
import unittest


ENGINE = (Path(__file__).resolve().parents[1] / "app/src/qualified/java/com/kaiser/rivet"
          "/browser/companion/engine/GeckoBrowserEngine.kt")


class RuntimeShellJiTTest(unittest.TestCase):
    def test_unexpected_gecko_stop_keeps_the_activity_front_or_reattaching(self):
        source = ENGINE.read_text()
        stopped = source.split("private fun runtimeStopped() {", 1)[1].split("\n    }", 1)[0]
        self.assertIn("if (closing) return finishProcess()", stopped)
        self.assertEqual(stopped.count("finishProcess()"), 1)
        self.assertIn("failed = true", stopped)
        self.assertIn("browser.rendererLost(visit)", stopped)
        self.assertNotIn("navigate(", stopped)
        self.assertNotIn("chrome == null", stopped)
        self.assertNotIn("!foreground", stopped)

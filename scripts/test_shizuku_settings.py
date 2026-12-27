import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


class ShizukuSettingsTest(unittest.TestCase):
    def test_toggle_sits_in_phone_access_and_reads_live_controller_state(self):
        settings = (ROOT / "app/src/main/java/com/kaiser/rivet/ui/provider/SettingsScreen.kt").read_text()
        start = settings.index("private fun ShizukuSettings")
        end = settings.index("private fun TermuxSettings")
        block = settings[start:end]
        self.assertIn("ShizukuSettings()", settings[:start])
        self.assertIn("controller.state.collectAsState()", block)
        self.assertIn("Switch(checked = state.toggleOn", block)
        self.assertIn("onCheckedChange = { controller.setEnabled(it) }", block)
        self.assertIn("Lifecycle.Event.ON_RESUME", block)
        self.assertIn("ShizukuCopy.SHELL_LIMITS", block)
        self.assertNotIn("danger", block.lower())

    def test_manifest_declares_shizuku_provider_and_visibility_only(self):
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
        self.assertIn('android:name="rikka.shizuku.ShizukuProvider"', manifest)
        self.assertIn('android:authorities="${applicationId}.shizuku"', manifest)
        self.assertIn('android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"', manifest)
        self.assertIn('android:multiprocess="false"', manifest)
        self.assertIn('<package android:name="moe.shizuku.privileged.api" />', manifest)

    def test_shizuku_copy_explains_identity_and_approvals(self):
        copy = (ROOT / "app/src/main/java/com/kaiser/rivet/shizuku/ShizukuState.kt").read_text()
        self.assertTrue(copy)
        self.assertNotIn("root access", copy.lower())
        self.assertNotIn("not root", copy.lower())
        self.assertIn("ADB shell", copy)
        self.assertIn("root", copy)
        self.assertIn("approval", copy.lower())
        errors = (ROOT / "app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt").read_text()
        self.assertIn("Shizuku stopped before the command finished", errors)
        self.assertIn("shizuku_wrong_identity", errors)


if __name__ == "__main__":
    unittest.main()

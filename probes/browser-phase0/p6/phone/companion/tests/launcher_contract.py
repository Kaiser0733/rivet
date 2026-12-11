#!/usr/bin/env python3
"""Read-only manifest, launcher layout, and trust-gate checks for this probe."""
import os
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

COMP = Path(os.environ.get("P6_COMPANION_SOURCE", Path(__file__).resolve().parents[1]))
MAIN = COMP / "src/main"
ROOT = "{http://schemas.android.com/apk/res/android}"
PERMISSION = "online.vastraalabs.rivet.probe.p6.phone.quick.permission.BRIDGE"

def attr(node, key):
    return node.get(ROOT + key)

class LauncherContract(unittest.TestCase):
    def setUp(self):
        self.manifest = ET.parse(MAIN / "AndroidManifest.xml").getroot()
        self.app = self.manifest.find("application")
        self.activities = {attr(el, "name"): el for el in self.app.findall("activity")}

    def test_public_entry_is_the_only_launcher(self):
        launcher = []
        for name, node in self.activities.items():
            filters = node.findall("intent-filter")
            if filters:
                launcher.append(name)
                self.assertEqual(len(filters), 1)
                self.assertEqual([(el.tag, attr(el, "name")) for el in filters[0]], [
                    ("action", "android.intent.action.MAIN"),
                    ("category", "android.intent.category.LAUNCHER"),
                ])
                self.assertEqual(attr(node, "exported"), "true")
                self.assertTrue(attr(node, "taskAffinity").endswith(".companion.info"))
        self.assertEqual(launcher, [".CompanionInfoActivity"])

    def test_signed_entries_are_not_launchers(self):
        permissions = {attr(p, "name"): attr(p, "protectionLevel") for p in self.manifest.findall("permission")}
        self.assertEqual(permissions, {PERMISSION: "signature"})
        self.assertEqual(attr(self.activities[".LaunchActivity"], "permission"), PERMISSION)
        self.assertEqual(attr(self.activities[".ProbeActivity"], "exported"), "false")
        self.assertEqual([(attr(s, "name"), attr(s, "permission")) for s in self.app.findall("service")],
                         [(".BridgeService", PERMISSION)])

    def test_launcher_renders_static_resources_only(self):
        java_dir = MAIN / "java/online/vastraalabs/rivet/probe/p6/phone/companion"
        source = (java_dir / "CompanionInfoActivity.java").read_text()
        calls = re.findall(r"(\w+)\(", source)
        self.assertEqual(calls, ["onCreate", "onCreate", "setContentView"])
        info = ET.parse(MAIN / "res/layout/companion_info.xml").getroot()
        self.assertEqual({node.tag for node in info.iter()}, {"ScrollView", "LinearLayout", "ImageView", "TextView"})
        for node in info.iter():
            self.assertIsNone(attr(node, "onClick"))

    def test_label_and_both_icon_resources(self):
        self.assertEqual(attr(self.app, "label"), "@string/p6_browser_name")
        self.assertEqual(attr(self.app, "icon"), "@mipmap/ic_p6_browser")
        self.assertEqual(attr(self.app, "roundIcon"), "@mipmap/ic_p6_browser")
        info = self.activities[".CompanionInfoActivity"]
        self.assertEqual(attr(info, "label"), attr(self.app, "label"))
        self.assertEqual(attr(info, "icon"), attr(self.app, "icon"))
        res = MAIN / "res"
        self.assertEqual(ET.parse(res / "mipmap-anydpi/ic_p6_browser.xml").getroot().tag, "vector")
        self.assertEqual(ET.parse(res / "mipmap-anydpi-v26/ic_p6_browser.xml").getroot().tag, "adaptive-icon")
        values = ET.parse(res / "values/p6_browser.xml").getroot()
        self.assertEqual(values.find("string[@name='p6_browser_name']").text, "P6 Quick Browser")

if __name__ == "__main__":
    unittest.main()

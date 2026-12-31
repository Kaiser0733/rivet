"""The inert build must admit only the reviewed H icon and unchanged safety policy."""
from pathlib import Path
import runpy
import shutil
import tempfile
import unittest


CHECK = runpy.run_path(str(Path(__file__).with_name("verify-pair.py")))["verify_resources"]
SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/res"


class BrowserArtTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.res = Path(directory.name)
        for folder in ("xml", "drawable", "mipmap-anydpi-v26"):
            shutil.copytree(SOURCE / folder, self.res / folder)
        shutil.copytree(SOURCE / "drawable-nodpi", self.res / "drawable-nodpi-v4")
        for density in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
            shutil.copytree(SOURCE / f"mipmap-{density}", self.res / f"mipmap-{density}-v4")
        (self.res / "values").mkdir()
        shutil.copyfile(SOURCE / "values/strings.xml", self.res / "values/values.xml")

    def test_exact_packaged_resources_only(self):
        CHECK(self.res)
        override = self.res / "mipmap-anydpi-v26/other.xml"
        override.write_bytes((override.parent / "browser_launcher.xml").read_bytes())
        with self.assertRaisesRegex(ValueError, "unreviewed resources"):
            CHECK(self.res)

    def test_adaptive_browser_icon_has_no_monochrome_layer(self):
        for name in ("browser_launcher.xml", "browser_launcher_round.xml"):
            xml = (self.res / "mipmap-anydpi-v26" / name).read_text()
            self.assertNotIn("<monochrome", xml)
            self.assertIn("@drawable/browser_launcher_foreground", xml)
            self.assertIn("@drawable/browser_background", xml)

    def test_existing_path_cannot_replace_the_art(self):
        for path in self.res.rglob("browser_*"):
            if not path.is_file():
                continue
            with self.subTest(path=path.name):
                old = path.read_bytes()
                try:
                    path.write_bytes(old + b"x")
                    with self.assertRaisesRegex(ValueError, "unknown artifact"):
                        CHECK(self.res)
                finally:
                    path.write_bytes(old)

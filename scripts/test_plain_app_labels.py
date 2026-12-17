from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
GATE = ROOT / "scripts/verify_plain_app_labels.py"


class PlainAppLabelStageJiTTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.tmp = Path(scratch.name)
        self.rivet = self.tmp / "rivet.zip"
        self.browser = self.tmp / "browser.zip"
        self.receipt(self.rivet, "com.kaiser.rivet")
        self.receipt(self.browser, "com.kaiser.rivet.browser")
        self.runner = self.tmp / "aapt2"
        self.runner.write_text(
            "#!/bin/sh\n[ \"$1 $2\" = 'dump badging' ] || exit 2\ncat \"$3.badging\"\n"
        )
        self.runner.chmod(0o755)

    def receipt(self, artifact, package, version="2.2.0", label=b"", dex=b""):
        Path(str(artifact) + ".badging").write_text(
            f"package: name='{package}' versionCode='46' versionName='{version}'\n"
        )
        with ZipFile(artifact, "w") as archive:
            archive.writestr("resources.arsc", b"Rivet\0" + label)
            archive.writestr("classes.dex", dex)

    def gate(self, *args):
        return subprocess.run([sys.executable, GATE, *args], capture_output=True, text=True)

    def pair(self):
        return self.gate(
            "pair", "--aapt2", self.runner, "--code", "46", "--version", "2.2.0",
            self.rivet, self.browser,
        )

    def test_plain_source_and_pair_are_accepted(self):
        for result in (self.gate("source", ROOT), self.pair()):
            self.assertEqual(0, result.returncode, result.stderr)

    def test_old_about_and_browser_footer_receipts_fail_with_normal_badging(self):
        for path, name in ((self.rivet, "com.kaiser.rivet"), (self.browser, "com.kaiser.rivet.browser")):
            for encoding in ("utf-8", "utf-16-le"):
                with self.subTest(package=name, encoding=encoding):
                    self.receipt(path, name, label="H test · 14d56d3cc2e9".encode(encoding))
                    result = self.pair()
                    self.assertEqual(2, result.returncode, result.stderr)
                    self.assertIn(f"Stale build label in {name} resources.arsc", result.stderr)
            self.receipt(path, name)

    def test_badging_suffix_and_hardcoded_footer_fail_independently(self):
        self.receipt(self.browser, "com.kaiser.rivet.browser", version="2.2.0-h.14d56d3cc2e9-browser")
        self.assertIn("pinned plain version", self.pair().stderr)
        self.receipt(self.browser, "com.kaiser.rivet.browser", dex=b"H test")
        self.assertIn("Stale build label", self.pair().stderr)

    def test_old_overlay_is_rejected_in_both_stage_source_sets(self):
        for prefix in ("app/src/main", "rivet-browser/app/src/qualified"):
            values = self.tmp / prefix / "res/values"
            values.mkdir(parents=True)
            (values / "strings.xml").write_text("<resources/>")
        files = sorted(self.tmp.glob("*/**/strings.xml"))
        self.assertEqual(2, len(files))
        for file in files:
            with self.subTest(path=file):
                file.write_text('<resources><string name="test_build_id">H test · old</string></resources>')
                result = self.gate("source", self.tmp)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(f"Stale build label in {file.relative_to(self.tmp)}", result.stderr)
                file.write_text("<resources/>")

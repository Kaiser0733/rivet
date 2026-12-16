import importlib.util
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from xml.etree import ElementTree


MODULE = Path(__file__).resolve().parents[1] / "docs/qa/h-test-label.py"
SPEC = importlib.util.spec_from_file_location("h_test_label", MODULE)
stamping = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(stamping)


class BuildLabelJiTTest(unittest.TestCase):
    def with_checkout(self, body):
        with TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=root, text=True).strip()
            git("init", "-q")
            for relative in stamping.PATHS:
                path = root / relative
                path.parent.mkdir(parents=True)
                path.write_bytes(stamping.EMPTY)
            git("add", *(str(path) for path in stamping.PATHS))
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "commit", "-qm", "Untouched version resources")
            body(root, git("rev-parse", "HEAD"), git)

    def test_in_app_label_preserves_source_receipt_and_restores_exactly(self):
        def check(root, sha, git):
            stamping.label_pair(root, "apply", sha)
            labels = [ElementTree.parse(root / path).find("string").text for path in stamping.PATHS]
            self.assertEqual(labels, [f"H test · {sha[:12]}"] * 2)
            self.assertEqual(git("diff", "--name-only").splitlines(), [str(path) for path in stamping.PATHS])
            stamping.label_pair(root, "restore", sha)
            self.assertEqual(git("status", "--porcelain"), "")
        self.with_checkout(check)

    def test_stage_versions_distinguish_apps_and_source_without_changing_update_code(self):
        def check(root, sha, git):
            names = stamping.test_version_names(sha)
            self.assertEqual(names, {
                "com.kaiser.rivet": f"2.2.0-h.{sha[:12]}-rivet",
                "com.kaiser.rivet.browser": f"2.2.0-h.{sha[:12]}-browser",
            })
            gradle = stamping.owner_manifest_gradle(root, sha)
            self.assertIn("withBuildType('release')", gradle)
            self.assertIn("output.versionCode.set(46)", gradle)
            self.assertIn("variant.outputs.size() != 1", gradle)
            for package, name in names.items():
                self.assertIn(f"'{package}': '{name}'", gradle)
            with self.assertRaises(ValueError):
                stamping.owner_manifest_gradle(root, "0" * 40)
            self.assertEqual(git("status", "--porcelain"), "")
        self.with_checkout(check)

    def test_stage_and_sign_check_accept_only_exact_name_code_and_package(self):
        tip = "186cc852f45e" + "0" * 28
        names = {
            "com.kaiser.rivet": "2.2.0-h.186cc852f45e-rivet",
            "com.kaiser.rivet.browser": "2.2.0-h.186cc852f45e-browser",
        }
        for package, version in names.items():
            good = f"package: name='{package}' versionCode='46' versionName='{version}'"
            stamping.verify_test_badging(good, package, tip)
            for wrong in ("2.2.0", version.replace("186cc852f45e", "abc" * 4),
                          next(v for v in names.values() if v != version)):
                with self.assertRaises(ValueError):
                    stamping.verify_test_badging(good.replace(version, wrong), package, tip)
            for wrong in (good.replace("'46'", "'47'"), good.replace(package, package + ".other"),
                          f"{good}\n{good}"):
                with self.assertRaises(ValueError):
                    stamping.verify_test_badging(wrong, package, tip)

    def test_wrong_source_or_partially_stamped_pair_cannot_change_other_file(self):
        def check(root, sha, git):
            with self.assertRaises(ValueError):
                stamping.label_pair(root, "apply", "0" * 40)
            self.assertEqual(git("status", "--porcelain"), "")
            (root / stamping.PATHS[1]).write_text("<resources/>")
            with self.assertRaises(ValueError):
                stamping.label_pair(root, "apply", sha)
            self.assertEqual((root / stamping.PATHS[0]).read_bytes(), stamping.EMPTY)
        self.with_checkout(check)

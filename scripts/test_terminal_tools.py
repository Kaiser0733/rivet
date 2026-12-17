"""Checks-only terminal-toolchain contract, independent of the Android build."""
import importlib.util
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "toolchain/terminal-tools"
NATIVE = ROOT / "toolchain/src/main/jniLibs/arm64-v8a"


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


verify = load(TOOLS / "verify.py")


class TerminalToolsTest(unittest.TestCase):
    def test_recipe_pins_and_verifier_cover_every_advertised_native_command(self):
        manifest = [line.split() for line in (TOOLS / "sources.tsv").read_text().splitlines()
                    if line and not line.startswith("#")]
        self.assertEqual(len(manifest), 8)
        for name, sha, url in manifest:
            with self.subTest(name=name):
                self.assertRegex(sha, r"^[0-9a-f]{64}$")
                self.assertTrue(url.startswith("https://"), url)
        recipe = (TOOLS / "build.sh").read_text()
        runtime = (ROOT / "app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt").read_text()
        for command, filename in verify.BINARIES.items():
            with self.subTest(command=command):
                self.assertIn(f'"{command}" to "{filename}"', runtime)
                self.assertIn(filename, recipe)
        for name in ("build.sh", "import-candidate.sh"):
            subprocess.run(["bash", "-n", str(TOOLS / name)], check=True)

    def test_real_busybox_can_supply_the_already_shipped_gzip(self):
        size, compressed, digest = verify.inspect(NATIVE / "libbusybox.so")
        self.assertGreater(size, compressed)
        self.assertEqual(len(digest), 64)
        self.assertIn("CONFIG_GZIP=y", (ROOT / "toolchain/busybox.config").read_text())

    def test_source_only_is_not_packaged_and_partial_set_is_rejected(self):
        expected = set(verify.BINARIES.values())
        present = {path.name for path in NATIVE.iterdir()} & expected
        if not present:
            self.assertFalse((ROOT / "toolchain/src/main/assets/terminal-tool-notices").exists())
            return
        self.assertEqual(present, expected)
        notice = ROOT / "toolchain/src/main/assets/terminal-tool-notices"
        self.assertTrue((notice / "LICENSE-SHA256SUMS").is_file())
        self.assertTrue((notice / "SOURCES.tsv").is_file())
        for filename in sorted(present):
            with self.subTest(filename=filename):
                verify.inspect(NATIVE / filename)

    def test_missing_non_executable_fake_and_non_android_inputs_are_not_shippable(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            with self.assertRaises(ValueError):
                verify.inspect(d / "librivet_gh.so")
            shim = d / "shim"
            shim.write_text("not ELF")
            with self.assertRaises(ValueError):
                verify.inspect(shim)
            shim.chmod(stat.S_IRUSR | stat.S_IXUSR)
            with self.assertRaises(subprocess.CalledProcessError):
                verify.inspect(shim)
            ls = Path("/bin/ls")
            if ls.exists() and os.access(ls, os.X_OK):
                with self.assertRaises(ValueError):
                    verify.inspect(ls)


if __name__ == "__main__":
    unittest.main()

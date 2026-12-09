import importlib.machinery
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile


ASSETS = Path(__file__).resolve().parents[1] / "toolchain/src/main/assets"
TLS = "_ssl"
IDNA = "unicodedata"

# Some host builds compile these modules into the executable. The Android
# build ships them as extensions; use its import order for these two names.
DYNAMIC_IMPORTS = """
import sys
from importlib.machinery import PathFinder
class AndroidExtensions:
    def find_spec(self, name, path=None, target=None):
        if name in ('_ssl', 'unicodedata'):
            spec = PathFinder.find_spec(name, path)
            if spec is None:
                raise ModuleNotFoundError(name)
            return spec
if {'_ssl', 'unicodedata'} & set(sys.builtin_module_names):
    sys.meta_path.insert(0, AndroidExtensions())
"""


@unittest.skipUnless(sys.version_info[:2] == (3, 12) and Path("/proc/self/exe").exists(),
                     "requires Linux CPython 3.12 for the bundled standard library")
class PythonNetworkModulesTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.home = root / "python"
        self.native = root / "native"
        self.native.mkdir()
        interpreter = self.native / "libpython3.so"
        shutil.copy2(Path("/proc/self/exe").resolve(), interpreter)
        self.command = root / "python3"
        self.command.symlink_to(interpreter)
        with zipfile.ZipFile(ASSETS / "python-stdlib.zip") as bundle:
            bundle.extractall(self.home)
        stdlib = self.home / "lib/python3.12"
        dynload = stdlib / "lib-dynload"
        dynload.mkdir(exist_ok=True)
        for directory in {Path(p) for p in sys.path if Path(p).name == "lib-dynload"}:
            for library in directory.glob("*.so"):
                (dynload / library.name).symlink_to(library)
        self.original = {}
        for name in (TLS, IDNA):
            filename = self.native / ("libpyext_" + name + ".so")
            links = list(dynload.glob(name + ".*.so"))
            if links:
                link = links[0]
                self.original[name] = link.resolve()
                link.unlink()
                filename.symlink_to(self.original[name])
            else:
                link = dynload / (name + importlib.machinery.EXTENSION_SUFFIXES[0])
            link.symlink_to(filename)
        (stdlib / ".rivet-native").mkdir()
        for asset in (ASSETS / "python-network").glob("*.py"):
            shutil.copyfile(asset, stdlib / asset.name)
        self.dynload = dynload

    def run_python(self, body, session="a" * 32):
        env = {**os.environ, "PYTHONHOME": str(self.home), "PYTHONPATH": "",
               "RIVET_PYTHON_SESSION": session}
        return subprocess.run([self.command, "-B", "-S", "-c", DYNAMIC_IMPORTS + body],
                              cwd=self.home, env=env, text=True, capture_output=True, timeout=15)

    def break_module(self, name):
        path = self.native / ("libpyext_" + name + ".so")
        path.unlink(missing_ok=True)
        path.write_bytes(b"bad ELF")
        return path

    def test_broken_ssl_reports_the_loader_error_not_an_unknown_url_type(self):
        self.break_module(TLS)
        p = self.run_python("""
import urllib.request
urllib.request.build_opener(urllib.request.ProxyHandler({})).open("https://127.0.0.1:0/", timeout=0.1)
""")
        self.assertNotEqual(0, p.returncode)
        self.assertIn("Sandbox Python could not load _ssl:", p.stderr)
        self.assertIn("libpyext__ssl.so", p.stderr)
        self.assertNotIn("unknown url type", p.stderr)

    def test_broken_unicode_reports_the_loader_error_not_an_unknown_codec(self):
        self.break_module(IDNA)
        p = self.run_python("print('bücher'.encode('idna'))")
        self.assertNotEqual(0, p.returncode)
        self.assertIn("Sandbox Python could not load unicodedata:", p.stderr)
        self.assertIn("libpyext_unicodedata.so", p.stderr)
        self.assertNotIn("unknown encoding", p.stderr)

    def test_later_call_does_not_attempt_a_second_dlopen(self):
        target = self.break_module(TLS)
        first = self.run_python("import ssl")
        target.unlink()
        second = self.run_python("import ssl")
        self.assertIn("file too short", first.stderr)
        self.assertNotEqual(0, second.returncode)
        self.assertIn("failed earlier in this Rivet run", second.stderr)
        self.assertNotIn("No such file", second.stderr)
        if TLS in self.original:
            target.symlink_to(self.original[TLS])
            still_broken = self.run_python("import ssl")
            self.assertIn("failed earlier in this Rivet run", still_broken.stderr)
        new_session = self.run_python("import ssl", "b" * 32)
        if TLS in self.original:
            self.assertEqual(0, new_session.returncode, new_session.stderr)
        else:
            self.assertIn("No such file", new_session.stderr)

    def test_local_python_still_runs_with_broken_network_modules(self):
        self.break_module(TLS)
        self.break_module(IDNA)
        p = self.run_python("print(2 + 3); assert not {'_ssl', 'unicodedata'} & sys.modules.keys()")
        self.assertEqual((0, "5\n"), (p.returncode, p.stdout), p.stderr)

    def test_native_objects_work_without_the_data_zone_symlinks(self):
        if self.original.keys() != {TLS, IDNA}:
            self.skipTest("needs a host with both Python modules built as shared objects")
        for name in (TLS, IDNA):
            next(self.dynload.glob(name + ".*.so")).unlink()
        p = self.run_python("""
import ssl, urllib.request
assert any(isinstance(h, urllib.request.HTTPSHandler) for h in urllib.request.build_opener().handlers)
ctx = ssl.create_default_context()
assert ctx.verify_mode == ssl.CERT_REQUIRED and ctx.check_hostname
assert 'bücher'.encode('idna') == b'xn--bcher-kva'
""")
        self.assertEqual(0, p.returncode, p.stderr)


if __name__ == "__main__":
    unittest.main()

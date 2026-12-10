from contextlib import contextmanager
import importlib.machinery
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
import uuid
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
        overlays = ASSETS / "python-network"
        for asset in overlays.rglob("*.py"):
            shutil.copyfile(asset, stdlib / asset.relative_to(overlays))
        self.dynload = dynload
        self.session, self.owner = self.enterContext(self.native_owner())

    @contextmanager
    def native_owner(self):
        import fcntl

        session = uuid.uuid4().hex
        handles = {}
        descriptors = []
        try:
            for name, key in ((TLS, "RIVET_SSL_PERMIT"), (IDNA, "RIVET_UNICODE_PERMIT")):
                path = self.home / f"{session}-{name}.pipe"
                os.mkfifo(path, 0o600)
                fd = os.open(path, os.O_RDWR | os.O_NONBLOCK)
                descriptors.append(fd)
                fcntl.lockf(fd, fcntl.LOCK_EX | fcntl.LOCK_NB, 1, 1, os.SEEK_SET)
                os.write(fd, b"Y")
                info = os.fstat(fd)
                handles[key] = f"{info.st_dev}:{info.st_ino}:{path}"
            yield session, handles
        finally:
            for fd in descriptors:
                os.close(fd)

    def start_python(self, body, session=None, owner=None, trace=None):
        if session is None:
            session, owner = self.session, self.owner
        env = {**os.environ, "PYTHONHOME": str(self.home), "PYTHONPATH": "",
               "RIVET_PYTHON_SESSION": session}
        if owner is not None:
            env.update(owner)
        if trace is not None:
            body = f"""
from importlib.machinery import ExtensionFileLoader
real_create = ExtensionFileLoader.create_module
def trace_create(loader, spec):
    if spec.name in ('_ssl', 'unicodedata'):
        with open({str(trace)!r}, 'a') as log:
            print(spec.name, file=log)
    return real_create(loader, spec)
ExtensionFileLoader.create_module = trace_create
""" + body
        return subprocess.Popen([self.command, "-B", "-S", "-c", DYNAMIC_IMPORTS + body],
                                cwd=self.home, env=env, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE)

    def run_python(self, *args):
        with self.start_python(*args) as child:
            out, err = child.communicate(timeout=15)
            return subprocess.CompletedProcess(child.args, child.returncode, out, err)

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

    def test_ascii_network_uses_no_unicode_native_mapping(self):
        self.break_module(IDNA)
        trace = self.home / "loads"
        p = self.run_python("""
from encodings import idna
import socket
assert socket.getaddrinfo("127.0.0.1", 443, type=socket.SOCK_STREAM)
assert "example.org.".encode("idna") == b"example.org."
assert b"example.org.".decode("idna") == "example.org."
for bad in ("x"*64, "a..b"):
    try:
        bad.encode("idna")
    except UnicodeError:
        continue
    raise AssertionError("accepted invalid label")
assert "unicodedata" not in sys.modules
""", self.session, self.owner, trace)
        self.assertEqual((0, ""), (p.returncode, p.stdout), p.stderr)
        self.assertFalse(trace.exists())

    def test_idna_matches_the_shipped_codec_for_unicode_ace_and_invalid_names(self):
        if IDNA not in self.original:
            self.skipTest("needs a shared Unicode extension")
        ref = self.home / "stock_idna.py"
        with zipfile.ZipFile(ASSETS / "python-stdlib.zip") as z:
            ref.write_bytes(z.read("lib/python3.12/encodings/idna.py"))
        p = self.run_python(f"""
import runpy
from encodings import idna
old = runpy.run_path({str(ref)!r})
def outcome(call, value):
    try:
        return call(value)
    except Exception as exc:
        return type(exc), str(exc)
for value in ("example.", "bücher.de", "faß", "a。b", "a"*64, "a..b", "a\\x00",
              "x\\u202ey", "اx", "a\\u200db"):
    value = value.encode("ascii").decode("unicode_escape") if value.isascii() else value
    assert outcome(idna.Codec().encode, value) == outcome(old["Codec"]().encode, value)
for raw in (b"example", b"xn--bcher-kva", b"xn--fa-hia", b"xn--", b"xn--a", b"xn--invalid--"):
    assert outcome(idna.Codec().decode, raw) == outcome(old["Codec"]().decode, raw)
""")
        self.assertEqual(0, p.returncode, p.stderr)

    def test_old_children_cannot_consume_a_new_command_permit(self):
        trace = self.home / "stale-loads"
        with self.native_owner() as (old_session, old_handles):
            pass
        with self.native_owner() as (new_session, new_handles):
            for handles in (old_handles, new_handles):
                old = self.run_python("import ssl", old_session, handles, trace)
                self.assertNotEqual(0, old.returncode)
            self.assertFalse(trace.exists())
            fresh = self.run_python("import ssl", new_session, new_handles, trace)
            if TLS in self.original:
                self.assertEqual(0, fresh.returncode, fresh.stderr)
            self.assertEqual([TLS], trace.read_text().splitlines())

    def test_reservation_failure_names_the_runtime_and_asks_for_a_fresh_command(self):
        p = self.run_python("""
from importlib.machinery import ExtensionFileLoader
create = ExtensionFileLoader.create_module
def reserve(loader, spec):
    if spec.name == "unicodedata":
        raise ImportError("dlopen failed: couldn't reserve 1175552 bytes of address space")
    return create(loader, spec)
ExtensionFileLoader.create_module = reserve
import unicodedata
""")
        self.assertNotEqual(0, p.returncode)
        self.assertIn("Sandbox Python could not load unicodedata:", p.stderr)
        self.assertIn("reserve 1175552 bytes of address space", p.stderr)
        self.assertIn("Close other running tools and start a new command.", p.stderr)
        self.assertNotIn("Restart Rivet", p.stderr)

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
        with self.native_owner() as (session, owner):
            new_session = self.run_python("import ssl", session, owner)
        if TLS in self.original:
            self.assertEqual(0, new_session.returncode, new_session.stderr)
        else:
            self.assertIn("No such file", new_session.stderr)

    def test_unwritable_marker_does_not_let_the_next_child_retry(self):
        status = self.dynload.parent / ".rivet-native"
        status.chmod(0o555)
        if os.access(status, os.W_OK):  # Root can still write a read-only directory.
            status.rmdir()
            status.touch()
        trace = self.home / "loads"
        with self.native_owner() as (session, owner):
            target = self.break_module(TLS)
            first = self.run_python("import ssl", session, owner, trace)
            self.assertNotEqual(0, first.returncode)
            self.assertIn("file too short", first.stderr)
            self.assertIn("Could not record", first.stderr)
            target.unlink()
            if TLS in self.original:
                target.symlink_to(self.original[TLS])
            for _ in range(2):
                next_child = self.run_python("import ssl", session, owner, trace)
                self.assertNotEqual(0, next_child.returncode)
                self.assertIn("failed earlier in this Rivet run", next_child.stderr)
                self.assertIn("not be recorded on disk", next_child.stderr)
            self.assertEqual([TLS], trace.read_text().splitlines())
            local = self.run_python("print(3 + 4)", session, owner)
            self.assertEqual((0, "7\n"), (local.returncode, local.stdout))
        with self.native_owner() as (session, owner):
            fresh = self.run_python("import ssl", session, owner, trace)
            if TLS in self.original:
                self.assertEqual(0, fresh.returncode, fresh.stderr)
        self.assertEqual([TLS, TLS], trace.read_text().splitlines())

    @contextmanager
    def stalled_load(self):
        entered = self.home / "entered"
        release = self.home / "release"
        body = f"""
from importlib.machinery import ExtensionFileLoader
import os, time
real_create = ExtensionFileLoader.create_module
def stall(loader, spec):
    if spec.name == '_ssl':
        open({str(entered)!r}, 'w').close()
        deadline = time.monotonic() + 15
        while not os.path.exists({str(release)!r}) and time.monotonic() < deadline:
            time.sleep(.01)
    return real_create(loader, spec)
ExtensionFileLoader.create_module = stall
import ssl
"""
        with self.start_python(body) as first:
            try:
                deadline = time.monotonic() + 4
                while not entered.exists() and first.poll() is None and time.monotonic() < deadline:
                    time.sleep(.01)
                self.assertTrue(entered.exists())
                yield first, release
            finally:
                release.touch()
                if first.poll() is None:
                    first.kill()
                first.communicate()

    def test_a_child_killed_during_a_load_blocks_waiters_not_other_modules(self):
        trace = self.home / "loads"
        with self.stalled_load() as (first, _), self.start_python("import ssl", self.session, self.owner, trace) as waiter:
            with self.assertRaises(subprocess.TimeoutExpired):
                waiter.wait(timeout=.25)
            first.kill()
            _, err = waiter.communicate(timeout=5)
            self.assertIn("did not finish", err)
            self.assertFalse(trace.exists())
        self.run_python("import unicodedata", self.session, self.owner, trace)
        self.assertEqual([IDNA], trace.read_text().splitlines())

    def test_successful_children_share_the_permit_and_a_busy_wait_does_not_latch(self):
        if TLS not in self.original:
            self.skipTest("requires a shared TLS extension for successful loads")
        trace = self.home / "loads"
        with self.stalled_load() as (first, release):
            busy = self.run_python("import ssl", self.session, self.owner, trace)
            self.assertIn("another child is still loading", busy.stderr)
            self.assertNotIn("failed earlier", busy.stderr)
            self.assertFalse(trace.exists())
            with self.start_python("import ssl", self.session, self.owner, trace) as second:
                with self.assertRaises(subprocess.TimeoutExpired):
                    second.wait(timeout=.25)
                release.touch()
                _, err = second.communicate(timeout=5)
                self.assertEqual(0, second.returncode, err)
            _, err = first.communicate(timeout=5)
            self.assertEqual(0, first.returncode, err)
        third = self.run_python("import ssl", self.session, self.owner, trace)
        self.assertEqual(0, third.returncode, third.stderr)
        self.assertEqual([TLS, TLS], trace.read_text().splitlines())

    def test_a_closed_owner_or_mismatched_handle_cannot_grant_or_latch(self):
        trace = self.home / "loads"
        with self.native_owner() as (session, owner):
            swapped = {**owner, "RIVET_SSL_PERMIT": owner["RIVET_UNICODE_PERMIT"]}
            bad_ino = {**owner, "RIVET_SSL_PERMIT": "0:0:" + owner["RIVET_SSL_PERMIT"].split(":", 2)[2]}
            for handle, permits in ((uuid.uuid4().hex, owner), (session, swapped), (session, bad_ino), (session, {})):
                result = self.run_python("import ssl", handle, permits, trace)
                self.assertIn("could not check the load with Rivet", result.stderr)
            self.assertFalse(trace.exists())
            self.run_python("import ssl", session, owner, trace)
            self.assertEqual([TLS], trace.read_text().splitlines())
        if TLS in self.original:
            gone = self.run_python("import ssl", session, owner, trace)
            self.assertIn("the Rivet run ended", gone.stderr)
            self.assertEqual([TLS], trace.read_text().splitlines())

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
""", "")
        self.assertEqual(0, p.returncode, p.stderr)


if __name__ == "__main__":
    unittest.main()

"""Loopback only. Exercise pip from the exact wheel shipped inside python-stdlib.zip."""
import io
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "toolchain/src/main/assets"
SCRIPT = ASSETS / "python-network/_rivet_fetch.py"
WHEEL = "rivet_fixture-0.1-py3-none-any.whl"


def fixture_wheel():
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as wheel:
        meta = "rivet_fixture-0.1.dist-info/"
        wheel.writestr("rivet_fixture.py", "VALUE = 42\n")
        wheel.writestr(meta + "METADATA", "Metadata-Version: 2.1\nName: rivet-fixture\nVersion: 0.1\n")
        wheel.writestr(meta + "WHEEL", "Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n")
        names = wheel.namelist() + [meta + "RECORD"]
        wheel.writestr(names[-1], "".join(f"{name},,\n" for name in names))
    return data.getvalue()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path.startswith("/redirect"):
            self.send_response(302)
            self.send_header("Location", "/demo" if self.path == "/redirect" else "http://127.0.0.1:0/demo")
            self.end_headers()
            return
        if self.path == "/simple/rivet-fixture/":
            body = f'<a href="/{WHEEL}">{WHEEL}</a>'.encode()
            mime = "text/html"
        elif self.path == "/" + WHEEL:
            body, mime = fixture_wheel(), "application/octet-stream"
        elif self.path in ("/demo", "/short"):
            body, mime = b"verified", "text/plain"
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body) + (self.path == "/short")))
        self.end_headers()
        self.wfile.write(body)


@unittest.skipUnless(shutil.which("openssl"), "needs the OpenSSL fixture generator")
class TerminalHttpsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        cls.ca = cls.root / "ca.pem"
        key = cls.root / "key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=fixture", "-addext", "subjectAltName=IP:127.0.0.1",
                        "-keyout", key, "-out", cls.ca], capture_output=True, check=True)
        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.addClassCleanup(server.server_close)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cls.ca, key)
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        cls.base = f"https://127.0.0.1:{server.server_port}"
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.shutdown)
        cls.pip = cls.root / "pip-24.0-py3-none-any.whl"
        with zipfile.ZipFile(ASSETS / "python-stdlib.zip") as archive:
            cls.pip.write_bytes(archive.read("lib/python3.12/ensurepip/_bundled/" + cls.pip.name))

    def run_cli(self, *args, trusted=True):
        cert = self.ca if trusted else ASSETS / "ca-certificates.pem"
        env = {"HOME": str(self.root), "PATH": os.environ["PATH"], "PYTHONPATH": str(self.pip),
               "PIP_CONFIG_FILE": os.devnull, "PIP_DISABLE_PIP_VERSION_CHECK": "1", "PIP_CERT": str(cert),
               "SSL_CERT_FILE": str(cert), "PIP_DEFAULT_TIMEOUT": "30"}
        # -P keeps the Android _ssl.py beside _rivet_fetch.py from shadowing
        # the host's SSL extension. PYTHONPATH still selects the bundled pip.
        return subprocess.run([sys.executable, "-BPS", *args], env=env, cwd=self.root, text=True,
                              capture_output=True, timeout=20)

    def install(self, trusted):
        return self.run_cli("-m", "pip", "install", "--retries=0", "--no-cache-dir", "--no-deps",
                            "--only-binary=:all:", "--target", "good" if trusted else "bad",
                            "--index-url", self.base + "/simple", "rivet-fixture==0.1", trusted=trusted)

    def test_bundled_pip_network_install_and_wrong_ca(self):
        wrong = self.install(False)
        self.assertNotEqual(0, wrong.returncode)
        self.assertIn("CERTIFICATE_VERIFY_FAILED", wrong.stdout + wrong.stderr)
        self.assertFalse((self.root / "bad/rivet_fixture.py").exists())
        ok = self.install(True)
        self.assertEqual(0, ok.returncode, ok.stderr)
        self.assertEqual("VALUE = 42\n", (self.root / "good/rivet_fixture.py").read_text())

    def test_fallbacks_follow_only_verified_redirects(self):
        for tool, flags in (("wget", "-qO-"), ("curl", "-fsSL")):
            with self.subTest(tool=tool):
                ok = self.run_cli(SCRIPT, tool, flags, self.base + "/redirect")
                self.assertEqual((0, "verified"), (ok.returncode, ok.stdout), ok.stderr)
                wrong = self.run_cli(SCRIPT, tool, flags, self.base + "/demo", trusted=False)
                self.assertNotEqual(0, wrong.returncode)
                self.assertIn("TLS verification failed", wrong.stderr)
                insecure = self.run_cli(SCRIPT, tool, flags, self.base + "/redirect-http")
                self.assertNotEqual(0, insecure.returncode)
                self.assertIn("downgrade", insecure.stderr)
                unknown = self.run_cli(SCRIPT, tool, "-k", self.base + "/demo")
                self.assertIn("unsupported option", unknown.stderr)

    def test_partial_response_and_http_error_preserve_destination(self):
        for tool, flag in (("wget", "-O"), ("curl", "-o")):
            with self.subTest(tool=tool):
                target = self.root / "saved"
                target.write_text("keep")
                for path in ("/short", "/missing"):
                    error = self.run_cli(SCRIPT, tool, flag, target, self.base + path)
                    self.assertNotEqual(0, error.returncode)
                    self.assertEqual("keep", target.read_text())
                ok = self.run_cli(SCRIPT, tool, flag, target, self.base + "/demo")
                self.assertEqual(0, ok.returncode, ok.stderr)
                self.assertEqual("verified", target.read_text())


if __name__ == "__main__":
    unittest.main()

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
import time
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

    def do_HEAD(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", "8")
        self.end_headers()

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
        elif self.path == "/echo":
            body = (f"ua={self.headers.get('User-Agent', '')}\n"
                    f"x-test={self.headers.get('X-Test', '')}\n").encode()
            mime = "text/plain"
        elif self.path == "/slow":
            time.sleep(0.8)
            body, mime = b"verified", "text/plain"
        elif self.path in ("/demo", "/short"):
            body, mime = b"verified", "text/plain"
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body) + (self.path == "/short")))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
            pass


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

    def test_curl_help_lists_the_supported_flags(self):
        curl = self.run_cli(SCRIPT, "curl", "--help")
        self.assertEqual(0, curl.returncode, curl.stderr)
        for flag in ("-m", "-w", "-I", "-A", "-H", "--max-size", "status=200"):
            self.assertIn(flag, curl.stdout)
        wget = self.run_cli(SCRIPT, "wget", "--help")
        self.assertEqual(0, wget.returncode, wget.stderr)
        self.assertIn("wget [-q]", wget.stdout)

    def test_curl_prints_status_type_and_size_by_default(self):
        ok = self.run_cli(SCRIPT, "curl", self.base + "/demo")
        self.assertEqual((0, "verified"), (ok.returncode, ok.stdout), ok.stderr)
        self.assertIn("status=200 type=text/plain size=8", ok.stderr)
        head = self.run_cli(SCRIPT, "curl", "-I", self.base + "/demo")
        self.assertEqual(0, head.returncode, head.stderr)
        self.assertTrue(head.stdout.startswith("HTTP/1.1 200"), head.stdout)
        self.assertIn("Content-Type: text/plain", head.stdout)
        self.assertIn("status=200 type=text/plain size=0", head.stderr)

    def test_curl_sends_user_agent_and_headers(self):
        reply = self.run_cli(SCRIPT, "curl", "-fsSL", "-A", "RivetTest/1.0",
                             "-H", "X-Test: hello world", self.base + "/echo")
        self.assertEqual(0, reply.returncode, reply.stderr)
        self.assertIn("ua=RivetTest/1.0", reply.stdout)
        self.assertIn("x-test=hello world", reply.stdout)
        override = self.run_cli(SCRIPT, "curl", "-A", "ignored", "-H", "User-Agent: Header/2.0",
                                self.base + "/echo")
        self.assertEqual(0, override.returncode, override.stderr)
        self.assertIn("ua=Header/2.0", override.stdout)

    def test_curl_write_out_max_size_and_max_time(self):
        target = self.root / "out.txt"
        written = self.run_cli(SCRIPT, "curl", "-fsSL", "-o", str(target),
                               "-w", "%{http_code} %{content_type} %{size_download}",
                               self.base + "/demo")
        self.assertEqual(0, written.returncode, written.stderr)
        self.assertEqual("200 text/plain 8", written.stdout)
        self.assertNotIn("status=", written.stderr)
        self.assertEqual("verified", target.read_text())

        kept = self.root / "keep.bin"
        kept.write_text("keep")
        too_large = self.run_cli(SCRIPT, "curl", "-o", str(kept), "--max-size", "5",
                                 self.base + "/demo")
        self.assertNotEqual(0, too_large.returncode)
        self.assertIn("exceeds --max-size 5 bytes", too_large.stderr)
        self.assertEqual("keep", kept.read_text())
        stdout_limited = self.run_cli(SCRIPT, "curl", "--max-size", "5", self.base + "/demo")
        self.assertNotEqual(0, stdout_limited.returncode)
        self.assertEqual("", stdout_limited.stdout)
        self.assertIn("exceeds --max-size", stdout_limited.stderr)

        timed = self.run_cli(SCRIPT, "curl", "-m", "0.2", self.base + "/slow")
        self.assertNotEqual(0, timed.returncode)
        self.assertIn("operation timed out", timed.stderr)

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

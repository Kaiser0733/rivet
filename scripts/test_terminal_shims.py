"""Host proof for the Python terminal shims and their line protocol."""
import base64
from pathlib import Path
import socket
import subprocess
import sys
import threading
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "toolchain/src/main/assets/python-network/_rivet_terminal.py"
TOKEN = "a1b2c3d4e5f60718293a4b5c6d7e8f90"


class FakeBridge:
    def __init__(self):
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.socket.bind(("127.0.0.1", 0))
        self.socket.listen(8)
        self.socket.settimeout(0.2)
        self.port = self.socket.getsockname()[1]
        self.requests = []
        self.clipboard = ""
        self.open_ok = True
        self._stop = threading.Event()
        self.thread = threading.Thread(target=self._serve, daemon=True)
        self.thread.start()

    def _serve(self):
        while not self._stop.is_set():
            try:
                client, _ = self.socket.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            with client:
                client.settimeout(2)
                line = b""
                while not line.endswith(b"\n"):
                    chunk = client.recv(4096)
                    if not chunk:
                        break
                    line += chunk
                parts = line.decode("utf-8").rstrip("\n").split("\t")
                if len(parts) != 4 or parts[0] != "RIVET1" or parts[1] != TOKEN:
                    client.sendall(b"ERR\tbad request\n")
                    continue
                command = parts[2]
                payload = "" if parts[3] == "-" else base64.b64decode(parts[3]).decode("utf-8")
                self.requests.append((command, payload))
                if command == "OPEN":
                    client.sendall(b"OK\n" if self.open_ok else b"ERR\tNo browser is available.\n")
                elif command == "CLIP_SET":
                    self.clipboard = payload
                    client.sendall(b"OK\n")
                elif command == "CLIP_GET":
                    encoded = base64.b64encode(self.clipboard.encode("utf-8")).decode("ascii")
                    client.sendall(("OK\t" + encoded + "\n").encode("ascii"))
                else:
                    client.sendall(b"ERR\tunknown command\n")

    def close(self):
        self._stop.set()
        self.socket.close()
        self.thread.join(timeout=2)


class TerminalShimsTest(unittest.TestCase):
    def setUp(self):
        self.bridge = FakeBridge()
        self.addCleanup(self.bridge.close)

    def env(self, bridge=True):
        env = {"PATH": "/system/bin:/system/xbin", "LANG": "C.UTF-8"}
        if bridge:
            env["RIVET_TERMINAL_BRIDGE"] = f"127.0.0.1:{self.bridge.port}"
            env["RIVET_TERMINAL_BRIDGE_TOKEN"] = TOKEN
        return env

    def run_shim(self, tool, *args, stdin="", bridge=True):
        return subprocess.run(
            [sys.executable, "-BPS", str(SCRIPT), tool, *args],
            input=stdin, text=True, capture_output=True, env=self.env(bridge), timeout=10,
        )

    def test_xdg_open_sends_only_http_and_https_urls(self):
        ok = self.run_shim("xdg-open", "https://github.com/login/device")
        self.assertEqual((0, ""), (ok.returncode, ok.stderr), ok.stderr)
        self.assertEqual([("OPEN", "https://github.com/login/device")], self.bridge.requests)
        for bad in ("file:///sdcard/secret", "not a url", "javascript:alert(1)", "https://user@example.com"):
            failed = self.run_shim("xdg-open", bad)
            self.assertEqual(1, failed.returncode, bad)
            self.assertIn("only http and https URLs can be opened", failed.stderr)
        self.assertEqual(1, len(self.bridge.requests))
        self.bridge.open_ok = False
        refused = self.run_shim("xdg-open", "https://example.com")
        self.assertEqual(1, refused.returncode)
        self.assertIn("No browser is available.", refused.stderr)

    def test_termux_clipboard_round_trip_arg_and_stdin(self):
        text = "B3A4-A320\nsecond line ✓"
        set_arg = self.run_shim("termux-clipboard-set", text)
        self.assertEqual((0, ""), (set_arg.returncode, set_arg.stderr))
        got = self.run_shim("termux-clipboard-get")
        self.assertEqual((0, text, ""), (got.returncode, got.stdout, got.stderr))
        set_stdin = self.run_shim("termux-clipboard-set", stdin="from stdin\n")
        self.assertEqual(0, set_stdin.returncode)
        self.assertEqual("from stdin\n", self.bridge.clipboard)

    def test_xclip_and_xsel_map_their_common_clipboard_flags(self):
        xclip_set = self.run_shim("xclip", "-in", "-selection", "clipboard", stdin="xclip text\n")
        self.assertEqual((0, ""), (xclip_set.returncode, xclip_set.stderr))
        xclip_get = self.run_shim("xclip", "-out", "-selection", "clipboard")
        self.assertEqual((0, "xclip text\n", ""), (xclip_get.returncode, xclip_get.stdout, xclip_get.stderr))
        xsel_set = self.run_shim("xsel", "--clipboard", "--input", stdin="xsel text")
        self.assertEqual(0, xsel_set.returncode)
        xsel_get = self.run_shim("xsel", "--clipboard", "--output")
        self.assertEqual((0, "xsel text", ""), (xsel_get.returncode, xsel_get.stdout, xsel_get.stderr))
        bad = self.run_shim("xclip", "-bogus")
        self.assertEqual(1, bad.returncode)
        self.assertIn("unsupported option", bad.stderr)

    def test_missing_bridge_is_a_plain_refusal_not_a_crash(self):
        for tool, args in (("xdg-open", ("https://example.com",)), ("termux-clipboard-get", ())):
            failed = self.run_shim(tool, *args, bridge=False)
            self.assertEqual(1, failed.returncode)
            self.assertIn("bridge is unavailable", failed.stderr)
            self.assertNotIn("Traceback", failed.stderr)

    def test_large_clipboard_is_refused_without_overflow(self):
        failed = self.run_shim("termux-clipboard-set", stdin="x" * (1024 * 1024 + 1))
        self.assertEqual(1, failed.returncode)
        self.assertIn("too large", failed.stderr)
        self.assertEqual([], self.bridge.requests)


if __name__ == "__main__":
    unittest.main()

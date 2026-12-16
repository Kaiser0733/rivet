#!/usr/bin/env python3
"""Isolated physical-lab Android *system log* check only. No APK, auth or UI hooks."""
import argparse
import base64
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import secrets
import struct
import subprocess
import sys
import threading
import time
from urllib.parse import unquote_to_bytes

HOST = "browser.rivet.test"
MAIN = "com.kaiser.rivet"
APP = MAIN + ".browser"
SCHEMA = "rivet.gv.system-log.v1"
STEPS = ("redirect-console", "http-failure", "resource-failure", "child-restart", "app-restart")
MATRIX = hashlib.sha256(("stock-first\n" + "\n".join(STEPS) + "\nstock-last\n").encode()).hexdigest()
PIN_FIELDS = ("main_sha256", "browser_sha256", "engine_sha256", "stock_sha256")
GAP = re.compile(rb"(?i)(?:chatty\x00|logd:\s*(?:lost|drop)|unexpected eof|(?:dropped|skipped) \d+ (?:lines|messages)|logcat read failure)")
NORMAL = re.compile(r":(?:sandboxed_tab|isolatedTab)(?:_disable_art_image_)?\d+$")


class Hold(Exception):
    """Never return raw device, command, page or error text."""


def need(ok, reason):
    if not ok:
        raise Hold(reason)


def nonce():
    return secrets.token_hex(16)


def address_forms(text):
    # Also detect a stable interior of encoded data independent of its byte alignment.
    raw = text.encode()
    yield raw.lower()
    for offset in (0, 1, 2):
        yield base64.b64encode(b"x" * offset + raw)[4:-4].lower()


def normalized(payload):
    raw = payload.replace(b"\0", b"")
    for _ in range(3):
        raw = re.sub(rb"\\(?:u00|x)([0-9a-fA-F]{2})", lambda m: bytes.fromhex(m[1].decode()), raw)
        if b"%" in raw:
            raw = unquote_to_bytes(raw)
    return raw.lower()


class Page:
    def __init__(self, step):
        self.step = step
        self.tokens = [nonce() for _ in range(5)]
        path, query, fragment, fault, done = self.tokens
        self.path = "/" + path + "?q=" + query
        self.location = self.path + "#" + fragment
        self.fault = "/" + fault
        self.done = "/" + done
        self.state = 0
        self.finished = threading.Event()

    def route(self, path):
        # Called serially. No device identifier, cookies, request logs or user data.
        if path == "/" and self.state == 0:
            self.state = 1
            return 302, self.location, b""
        if path == self.path and self.state == 1:
            self.state = 2
            expect = json.dumps("https://" + HOST + self.location)
            guard = "" if self.step.startswith("stock-") else "if ('PublicKeyCredential' in window) return;"
            # A success callback requires the exact fragment, not just HTTP arrival.
            action = ""
            if self.step == "resource-failure":
                action = "if ((await fetch('" + self.fault + "')).status !== 404) return;"
            if self.step == "redirect-console":
                action = "console.warn(location.href); console.error(location.href);"
            html = (
                "<!doctype html><meta charset=utf-8><title>Local lab</title><p id=s>Checking…</p>"
                "<script>(async () => { if (location.href !== " + expect + ") return;"
                + guard + action +
                "if ((await fetch('" + self.done + "')).ok) document.getElementById('s').textContent='Checked';"
                "})();</script>"
            )
            return (404 if self.step == "http-failure" else 200), None, html.encode()
        if path == self.fault and self.state == 2 and self.step == "resource-failure":
            self.state = 3
            return 404, None, b""
        expected = 3 if self.step == "resource-failure" else 2
        if path == self.done and self.state == expected:
            self.state = 4
            self.finished.set()
            return 200, None, b"ok"
        return 404, None, b""


class Fixture(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False

    def __init__(self, port):
        super().__init__(("127.0.0.1", port), Handler)
        self.faulted = threading.Event()
        self.lock = threading.Lock()
        self.page = None

    def handle_error(self, *_):
        self.faulted.set()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        with self.server.lock:
            page = self.server.page
            if self.headers.get("Host") != HOST or self.headers.get("Cookie") or self.headers.get("Authorization"):
                self.server.faulted.set()
                status, location, data = 400, None, b""
            elif not page:
                status, location, data = 404, None, b""
            else:
                status, location, data = page.route(self.path)
        self.send_response(status)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        if location:
            self.send_header("Location", location)
        self.end_headers()
        self.wfile.write(data)


def packet(stream):
    # Android logger_entry_v3/v4. Binary framing avoids logcat's text escaping,
    # line folding and truncation. Do not emit/persist decoded records.
    header = stream.read(4)
    need(len(header) == 4, "stream-ended")
    length, size = struct.unpack("<HH", header)
    need(size in (24, 28) and 0 < length <= 8192, "logger-format")
    rest = stream.read(size - 4)
    payload = stream.read(length)
    need(len(rest) == size - 4 and len(payload) == length, "short-read")
    pid, tid, _, _, buffer = struct.unpack_from("<iiIII", rest)
    return pid, tid, buffer, payload


def processes(text):
    parent, tabs = set(), set()
    for line in text.splitlines():
        fields = line.split(maxsplit=2)
        if len(fields) < 2 or not fields[0].isdigit():
            continue
        pid, name = int(fields[0]), fields[1]
        if name == APP:
            parent.add(pid)
        elif name.startswith(APP + ":") and NORMAL.fullmatch(name[len(APP):]):
            tabs.add(pid)
    need(len(parent) <= 1, "ambiguous-browser")
    return parent, tabs


def turnover(step, before, after, absent):
    parents, tabs = after
    need(len(parents) == 1 and tabs, "process-coverage")
    if step == "child-restart":
        need(absent and parents == before[0] and tabs.isdisjoint(before[1]), "child-turnover")
    elif step == "app-restart":
        need(absent and parents.isdisjoint(before[0]) and tabs.isdisjoint(before[1]), "app-turnover")


class Detector:
    def __init__(self, pages):
        self.needles = tuple(form for key in [HOST] + [n for page in pages for n in page.tokens]
                             for form in address_forms(key))
        self.markers = {}
        self.positive = set()
        self.hits = self.gaps = 0
        self.tail = {}
        self.armed = False
        self.seals = 0
        self.stock = pages[0] if len(pages) == 1 else None

    def feed(self, pid, tid, buffer, payload):
        # No PID, tag, package or priority filtering on candidates.
        if buffer == 0 and payload[1:].startswith(b"RivetLabSeal\0"):
            mark = payload.split(b"\0")[1]
            if mark in self.markers:
                if self.markers[mark].is_set():
                    self.gaps += 1
                self.armed = True
                self.seals += 1
                self.markers[mark].set()
        if not self.armed:
            return
        if GAP.search(payload):
            self.gaps += 1
        key = (pid, tid, buffer)
        body = payload[1:].split(b"\0", 1)
        part = body[1].rstrip(b"\0") if len(body) == 2 else payload
        joined = self.tail.get(key, b"") + part
        self.tail[key] = joined[-384:]
        if len(self.tail) > 4096:
            self.gaps += 1
            self.tail.clear()
        plain = normalized(payload) + b"\n" + normalized(joined)
        if any(s in plain for s in self.needles):
            self.hits += 1
        if (self.stock and buffer == 0 and body[0] == b"GeckoSession" and b"handleMessage " in part
                and b" uri=https://" + HOST.encode() + self.stock.path.encode() in part):
            self.positive.add(pid)


class Device:
    def __init__(self, serial):
        self.adb = ["adb", "-s", serial]

    def run(self, *cmd):
        out = subprocess.run([*self.adb, "shell", *cmd], stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=10)
        need(out.returncode == 0 and not out.stderr, "adb-command")
        return out.stdout.decode("utf-8", "replace").strip()

    def verify(self, package, digest):
        path = self.run("pm", "path", package)
        need(re.fullmatch(r"package:/data/app/[-_a-zA-Z0-9.=/~+]+/base\.apk", path), "apk-layout")
        actual = self.run("sha256sum", path.removeprefix("package:")).split()
        need(actual and actual[0] == digest, "installed-hash")

    def ready(self):
        need(self.run("getprop", "ro.product.cpu.abi") == "arm64-v8a", "abi")
        for prop in ("ro.boot.qemu", "ro.kernel.qemu"):
            need(self.run("getprop", prop) in ("", "0"), "not-physical")
        buffers = self.run("logcat", "-g", "-b", "all")
        for name in ("main", "system", "crash", "events", "radio"):
            need(re.search("(?m)^" + name + ":", buffers), "missing-buffer")
        need("denied" not in buffers.lower(), "buffer-denied")

    def pids(self):
        return processes(self.run("ps", "-A", "-o", "PID,ARGS"))


class Capture:
    def __init__(self, device, pages):
        self.device, self.scan = device, Detector(pages)
        self.stopping = threading.Event()
        self.broken = threading.Event()

    def read(self):
        try:
            while not self.stopping.is_set():
                self.scan.feed(*packet(self.proc.stdout))
        except Exception:
            if not self.stopping.is_set():
                self.broken.set()

    def __enter__(self):
        self.proc = subprocess.Popen([*self.device.adb, "exec-out", "logcat", "-B", "-b", "all",
                                      "-T", "1", "*:V"], stdin=subprocess.DEVNULL,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.thread = threading.Thread(target=self.read, daemon=True)
        self.thread.start()
        return self

    def check(self):
        need(not self.broken.is_set() and self.thread.is_alive() and self.proc.poll() is None,
             "lost-stream")
        need(self.scan.gaps == 0, "collector-gap")

    def seal(self):
        token = nonce()
        seen = self.scan.markers[token.encode()] = threading.Event()
        self.device.run("log", "-p", "i", "-t", "RivetLabSeal", token)
        need(seen.wait(8), "missing-marker")
        self.check()

    def __exit__(self, exc, *_):
        dropped = self.proc.poll() is not None or self.broken.is_set()
        self.stopping.set()
        self.proc.terminate()
        try:
            self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()
            dropped = True
        self.thread.join(5)
        errs = self.proc.stderr.read()
        self.proc.stdout.close()
        self.proc.stderr.close()
        if not exc:
            need(not (dropped or self.broken.is_set() or self.thread.is_alive() or errs), "unclean-logcat")


GUIDE = {
    "child-restart": "In the lab, terminate only renderer children, keep browser alive; wait for the next instruction.",
    "app-restart": "In the lab, stop the browser process, without clearing data. Wait for the next instruction.",
}


def phase(server, log, page):
    device = log.device
    log.seal()
    previous = device.pids()
    absent = False
    if page.step in GUIDE:
        need(previous[0] and previous[1], "pre-restart-processes")
        print(GUIDE[page.step], flush=True)
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            log.check()
            parents, tabs = device.pids()
            if page.step == "child-restart":
                need(parents == previous[0], "browser-replaced")
                absent = not (previous[1] & tabs)
            else:
                absent = not parents and not tabs
            if absent:
                break
            time.sleep(0.25)
        need(absent, "missing-turnover")
    with server.lock:
        server.page = page
    print(page.step + ": open or reload the isolated fixture root in the foreground.", flush=True)
    deadline = time.monotonic() + 180
    while not page.finished.wait(0.25):
        log.check()
        need(time.monotonic() < deadline and not server.faulted.is_set(), "page-coverage")
    current = device.pids()
    turnover(page.step, previous, current, absent)
    with server.lock:
        server.page = None
    time.sleep(3)
    log.seal()
    need(not server.faulted.is_set(), "fixture-error")
    return current


def stock_control(server, device, name, digest):
    device.verify(APP, digest)
    page = Page(name)
    with Capture(device, [page]) as log:
        parent, _ = phase(server, log, page)
        log.check()
    need(log.scan.positive & parent and not log.scan.gaps and log.scan.seals == 2, "stock-not-detected")
    device.verify(APP, digest)
    return 1


def pins_ok(pins):
    need(set(pins) == set(PIN_FIELDS) and all(type(v) is str and re.fullmatch("[0-9a-f]{64}", v)
         and v != "0" * 64 for v in pins.values()) and len(set(pins.values())) == len(pins), "identity")


def receipt(pins, run):
    pins_ok(pins)
    return dict(pins, schema=SCHEMA, source="physical", abi="arm64-v8a",
                run_id_sha256=run, matrix_sha256=MATRIX, stock_positive=2, pre_positive=len(STEPS),
                post_positive=len(STEPS), candidate_matches=0, completed=len(STEPS), required=len(STEPS),
                collector_gaps=0, child_turnover=1, app_turnover=1, verdict="PASS")


def verify(payload, pins):
    run = payload.get("run_id_sha256", "")
    need(type(run) is str and re.fullmatch("[0-9a-f]{64}", run) and run != "0" * 64, "run-identity")
    expect = receipt(pins, run)
    need(json.dumps(payload, sort_keys=True) == json.dumps(expect, sort_keys=True), "receipt-mismatch")


def scan(args, pins):
    import engine_intake
    need(args.private_isolated_lab and args.stock_device != args.candidate_device, "isolation")
    engine_intake.verify(args.aar, pins["engine_sha256"])
    stock, candidate = Device(args.stock_device), Device(args.candidate_device)
    for device in (stock, candidate):
        device.ready()
    candidate.verify(MAIN, pins["main_sha256"])
    candidate.verify(APP, pins["browser_sha256"])
    pages = [Page(step) for step in STEPS]
    with Fixture(args.port) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            pre = stock_control(server, stock, "stock-first", pins["stock_sha256"])
            with Capture(candidate, pages) as record:
                for page in pages:
                    phase(server, record, page)
                # Keep all accessible buffers streaming through delayed callbacks and teardown.
                time.sleep(15)
                record.seal()
            post = stock_control(server, stock, "stock-last", pins["stock_sha256"])
            need(pre and post and not server.faulted.is_set(), "control")
        finally:
            server.shutdown()
    need(all(page.state == 4 for page in pages), "incomplete")
    need(record.scan.seals == 2 * len(STEPS) + 1, "marker-coverage")
    need(not record.scan.gaps and not record.scan.hits, "candidate-match-or-gap")
    candidate.verify(MAIN, pins["main_sha256"])
    candidate.verify(APP, pins["browser_sha256"])
    payload = receipt(pins, hashlib.sha256(secrets.token_bytes(32)).hexdigest())
    verify(payload, pins)
    with args.output.open("x") as f:
        f.write(json.dumps(payload, sort_keys=True) + "\n")


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="op", required=True)
    run = commands.add_parser("scan")
    run.add_argument("--private-isolated-lab", action="store_true")
    run.add_argument("--stock-device", required=True)
    run.add_argument("--candidate-device", required=True)
    run.add_argument("--aar", type=Path, required=True)
    run.add_argument("--port", type=int, default=18443)
    run.add_argument("--output", type=Path, required=True)
    verify_cli = commands.add_parser("verify")
    verify_cli.add_argument("--receipt", type=Path, required=True)
    for cmd in (run, verify_cli):
        for name in PIN_FIELDS:
            cmd.add_argument("--" + name.replace("_", "-"), required=True)
    args = parser.parse_args()
    try:
        pins = {k: vars(args)[k] for k in PIN_FIELDS}
        pins_ok(pins)
        if args.op == "scan":
            scan(args, pins)
        else:
            text = args.receipt.read_text()
            payload = json.loads(text)
            verify(payload, pins)
            need(text == json.dumps(payload, sort_keys=True) + "\n", "noncanonical")
        print("SYSTEM_LOG_ONLY=pass release=no authenticated_access=no")
    except (Exception, KeyboardInterrupt) as error:
        label = str(error) if type(error) is Hold else "collector-or-input"
        print("HOLD reason=" + label + " release=no authenticated_access=no")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())

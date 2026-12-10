#!/usr/bin/env python3
"""Loopback origin and independent marker ledger for the P5 phone probe."""

import argparse
import json
import re
import secrets
import threading
from datetime import datetime, timezone
from http.cookies import CookieError, SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


EXPECTED_ACTIVE = {1: "B", 2: "A", 3: "B"}
FORM = b"intent=use-fixture"


class Trial:
    def __init__(self, number, file):
        self.number = number
        self.run = secrets.token_hex(8)
        self.account = "fixture-" + secrets.token_hex(4)
        self.cookie = secrets.token_urlsafe(24)
        self.prefix = "/p5/" + self.run
        self.phase = "setup"
        self.file = file
        self.lock = threading.RLock()
        self.events = []

    def record(self, event, **details):
        entry = dict(seq=len(self.events) + 1, utc=datetime.now(timezone.utc).isoformat(),
                     phase=self.phase, event=event, **details)
        self.events.append(entry)
        self.file.write(json.dumps(entry, sort_keys=True) + "\n")
        self.file.flush()

    def observation(self, args):
        if len(args) != 5:
            return ["expected: COUNT ACTIVE ACTIVE_MARKER OTHER_MARKER ACCOUNT"]
        count, active, first, second, account = args
        errors = []
        if count != "2":
            errors.append("tab count is not two")
        if active != EXPECTED_ACTIVE[self.number]:
            errors.append("selected tab differs from the trial plan")
        if account != self.account:
            errors.append("account differs from this run")
        markers = {(e["tab"], e["marker"]) for e in self.events
                   if e["phase"] == self.phase and e["event"] == "page"}
        for tab, marker in ((active, first), ("B" if active == "A" else "A", second)):
            if (tab, marker) not in markers:
                errors.append("no fresh authenticated marker for tab " + tab[:1])
        return errors

    def command(self, line):
        with self.lock:
            words = line.split()
            if not words:
                return {"error": "expected a command"}
            op, args = words[0], words[1:]
            if op == "quit":
                self.record("incomplete")
                return {"stop": True, "fixture": "INCOMPLETE"}
            expected = {"setup": "cut", "kill": "background", "background": "foreground",
                        "foreground": "finish"}
            if op != expected.get(self.phase):
                return {"error": "next boundary: " + expected.get(self.phase, "none")}
            if op in ("background", "foreground") and args:
                return {"error": op + " takes no arguments"}
            if op == "cut":
                errors = self.observation(args)
                if sum(e["event"] == "login-issued" for e in self.events) != 1:
                    errors.append("expected exactly one deliberate login")
                if errors:
                    return {"error": errors}
                self.record("operator-before-kill", tab=EXPECTED_ACTIVE[self.number], count=2,
                            first=args[2], other=args[3], account=self.account)
            if op == "finish":
                if len(args) != 5:
                    return {"error": "expected: COUNT ACTIVE ACTIVE_MARKER OTHER_MARKER ACCOUNT"}
                errors = self.observation(args)
                if any(e["phase"] != "setup" and
                       e["event"] in {"login-screen", "login-post", "unauthenticated"}
                       for e in self.events):
                    errors.append("sign-in request or lost session after the cut")
                result = "FIXTURE_MISMATCH" if errors else "FIXTURE_MATCH"
                self.record("operator-result", result=result, reasons=errors,
                            matched=not errors, selected=args[1] if args[1] in ("A", "B") else None,
                            first=args[2] if re.fullmatch("[0-9a-f]{12}", args[2]) else None,
                            other=args[3] if re.fullmatch("[0-9a-f]{12}", args[3]) else None)
                return {"stop": True, "fixture": result, "reasons": errors,
                        "device_verdict": "NOT_DETERMINED_BY_FIXTURE"}
            self.phase = {"cut": "kill", "background": "background", "foreground": "foreground"}[op]
            self.record("operator-boundary")
            return {"phase": self.phase}


class Pages(BaseHTTPRequestHandler):
    def log_message(self, *args):
        # Never log request headers, cookies, form bodies or arbitrary URLs.
        pass

    def send(self, code, body="", headers=()):
        payload = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Security-Policy", "default-src 'none'; form-action 'self'; base-uri 'none'")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Length", str(len(payload)))
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(payload)

    def route(self):
        if self.headers.get("Host") != f"127.0.0.1:{self.server.server_port}":
            self.send(421, "Use the fixture loopback address.")
            return None
        prefix = self.server.trial.prefix + "/"
        if not self.path.startswith(prefix):
            self.send(404)
            return None
        return self.path[len(prefix):]

    def do_GET(self):
        route = self.route()
        if route is None:
            return
        t = self.server.trial
        with t.lock:
            if route == "login":
                t.record("login-screen")
                self.send(200, "<meta name=viewport content='width=device-width,initial-scale=1'>"
                          f"<title>P5 synthetic login</title><h1>{t.account}</h1>"
                          "<form method=post><button name=intent value=use-fixture>"
                          "Sign in to the fixture</button></form>")
                return
            if route not in {"tab/A", "tab/B"}:
                self.send(404)
                return
            jar = SimpleCookie()
            try:
                jar.load(self.headers.get("Cookie", ""))
            except CookieError:
                pass
            token = jar.get("p5")
            if not token or not token.value.isascii() or not secrets.compare_digest(token.value, t.cookie):
                t.record("unauthenticated", tab=route[-1])
                self.send(401, "<title>P5 signed out</title><h1>Signed out</h1>")
                return
            tab = route[-1]
            marker = secrets.token_hex(6)
            t.record("page", tab=tab, marker=marker, account=t.account)
            self.send(200, "<meta name=viewport content='width=device-width,initial-scale=1'>"
                      f"<title>P5 tab {tab}</title><h1>Tab {tab}</h1><p>Account: {t.account}</p>"
                      f"<p>Server marker: <b>{marker}</b></p><p>Run: {t.run}</p>")

    def do_POST(self):
        route = self.route()
        if route is None:
            return
        if route != "login":
            self.send(404)
            return
        t = self.server.trial
        with t.lock:
            t.record("login-post")
            # The fixture has no username or password fields.
            if (self.headers.get("Content-Length") != str(len(FORM)) or
                    self.headers.get_content_type() != "application/x-www-form-urlencoded" or
                    self.rfile.read(len(FORM)) != FORM):
                self.send(400, "Use the fixture button.")
                return
            t.record("login-issued")
            self.send(303, headers=(("Set-Cookie", f"p5={t.cookie}; Path={t.prefix}/; "
                                                   "HttpOnly; SameSite=Strict; Max-Age=86400"),
                                    ("Location", t.prefix + "/tab/A")))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--trial", type=int, choices=EXPECTED_ACTIVE, required=True)
    p.add_argument("--out", type=Path, required=True, help="new evidence file; never overwritten")
    p.add_argument("--port", type=int, default=8765)
    a = p.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", a.port), Pages) as server, a.out.open("x") as evidence:
        t = Trial(a.trial, evidence)
        server.trial = t
        base = f"http://127.0.0.1:{server.server_port}{t.prefix}"
        ready = dict(trial=t.number, run=t.run, account=t.account, login=base + "/login",
                     tab_A=base + "/tab/A", tab_B=base + "/tab/B",
                     expected_active=EXPECTED_ACTIVE[t.number])
        t.record("ready", **ready)
        print(json.dumps(ready), flush=True)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            while True:
                try:
                    line = input()
                except (EOFError, KeyboardInterrupt):
                    line = "quit"
                reply = t.command(line)
                print(json.dumps(reply), flush=True)
                if reply.get("stop"):
                    return 1 if reply["fixture"] != "FIXTURE_MATCH" else 0
        finally:
            server.shutdown()
            thread.join()


if __name__ == "__main__":
    raise SystemExit(main())

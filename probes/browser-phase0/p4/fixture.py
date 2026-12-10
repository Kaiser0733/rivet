#!/usr/bin/env python3
"""Serve only the synthetic P4 fixture over USB reverse on loopback."""
import argparse
import json
import re
import secrets
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

PORT = 8764
PAGE = Path(__file__).with_name("heavy.html")
STEPS = ("worker-start", "load", "ready", "start", "done", "hidden", "shown", "returned", "worker-done")


def answer(run):
    rows = [(i, (17 * i + 11 * run) % 101) for i in range(4096)]
    picked = sorted((r for r in rows if r[0] % 8 == 3 and r[1] >= 50), key=lambda r: (-r[1], r[0]))
    return f"{len(picked)}-{sum((i + 1) * row[0] for i, row in enumerate(picked))}"


class Run:
    def __init__(self):
        self.page = secrets.token_hex(6)
        self.next = 0
        self.failed = False
        self.last_pass = self.last_pulse = 0

    def accept(self, event):
        if self.failed or self.next == len(STEPS) or event != STEPS[self.next]:
            self.failed = True
            return False
        self.next += 1
        return True


class Fixture(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, body, code=200, mime="text/plain"):
        data = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", mime + "; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def allowed(self):
        host = f"127.0.0.1:{self.server.server_port}"
        if self.headers.get("Host") != host or self.headers.get("Origin", f"http://{host}") != f"http://{host}":
            self.reply("Not the local P4 fixture.", 403)
            return False
        return True

    def record(self, n, event, valid=True, source="fixture"):
        run = self.server.runs[n]
        ok = valid and run.accept(event)
        if not ok:
            run.failed = True
        row = dict(t=time.time(), run=n, page=run.page, event=event, accepted=ok, source=source)
        print(json.dumps(row), file=self.server.events, flush=True)
        print(f"run {n}: {event}" + ("" if ok else " [REJECTED]"), flush=True)
        return ok

    def status(self, run):
        if run.failed:
            return 'failed'
        if run.next >= STEPS.index('worker-done'):
            return 'returned'
        return 'back' if run.next == STEPS.index('returned') else 'waiting'

    def do_GET(self):
        if not self.allowed():
            return
        m = re.fullmatch(r"/(run|status)/([123])", self.path)
        if not m:
            return self.reply("Not found", 404)
        n = int(m[2])
        run = self.server.runs[n]
        if m[1] == "status":
            return self.reply(self.status(run))
        if not self.record(n, "load"):
            return self.reply("Unexpected load or reload. Keep this trial's evidence.", 409)
        self.reply(PAGE.read_text().replace("@RUN@", str(n)).replace("@PAGE@", run.page), mime="text/html")

    def do_POST(self):
        if not self.allowed():
            return
        progress = re.fullmatch(r'/work/([123])/(\d{1,8})/16384-134209536', self.path)
        if progress:
            n, passes = int(progress[1]), int(progress[2]); run = self.server.runs[n]
            if not run.next or passes <= run.last_pass:
                return self.reply('Unexpected work counter', 409)
            run.last_pass = passes
            now = time.time()
            if not run.failed and run.next == STEPS.index('done') and now - run.last_pulse >= 0.5:
                run.last_pulse = now
                row = dict(kind='worker-progress', t=now, run=n, page=run.page, passes=passes)
                print(json.dumps(row), file=self.server.events, flush=True)
                print(f'run {n}: Rivet work pass {passes} during inventory', flush=True)
            return self.reply(self.status(run))
        observation = re.fullmatch(r"/observe/([123])/(rivet|companion)", self.path)
        if observation:
            n = int(observation[1]); run = self.server.runs[n]
            event = 'hidden' if observation[2] == 'rivet' else 'shown'
            if not run.failed and run.next == STEPS.index(event):
                self.record(n, event, source='adb-foreground')
            return self.reply('OK')
        m = re.fullmatch(r"/event/([123])/(worker|[a-f0-9]{12})/([a-z-]+)(?:/(\d+-\d+))?", self.path)
        if not m:
            return self.reply("Not found", 404)
        n, actor, event, result = int(m[1]), m[2], m[3], m[4]
        if event in ('hidden','shown'):
            return self.reply('Requires Android foreground observation', 403)
        worker = event in ("worker-start", "worker-done", "worker-timeout")
        if actor != ("worker" if worker else self.server.runs[n].page):
            return self.reply("Wrong page", 403)
        expected = answer(n) if event == "done" else "16384-134209536" if event == "worker-done" else None
        ok = self.record(n, event, result == expected)
        self.reply("OK" if ok else "Unexpected event or checksum; keep the evidence.", 200 if ok else 409)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("events", type=Path, help="fresh path for fixture JSONL; never overwritten")
    p.add_argument("--port", type=int, default=PORT)
    args = p.parse_args()
    with HTTPServer(("127.0.0.1", args.port), Fixture) as server, args.events.open("x") as server.events:
        server.runs = {i: Run() for i in (1, 2, 3)}
        print(f"P4 fixture listening on http://127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Run from the selected project through the real Rivet sandbox, not via ADB."""
import argparse
import time
from urllib.error import URLError
from urllib.request import ProxyHandler, Request, build_opener


def work(run, port):
    base = f"http://127.0.0.1:{port}"
    local = build_opener(ProxyHandler({}))

    def request(path, post=False):
        with local.open(Request(base + path, method="POST" if post else "GET"), timeout=3) as reply:
            return reply.read(256).decode()

    def mark(event):
        request(f"/event/{run}/worker/{event}", post=True)

    mark('worker-start')
    start = time.monotonic()
    passes = 0
    while time.monotonic() - start < 100:
        # Rebuild the index so the Rivet child is doing work while Gecko renders and backgrounds.
        rows = sorted((((i * 4051 + passes) % 16384, f'item-{i:05}') for i in range(16384)))
        count, total = len(rows), sum(key for key, label in rows)
        if (count, total) != (16384, 134209536):
            raise RuntimeError("Local inventory checksum mismatch")
        passes += 1
        state = request(f"/work/{run}/{passes}/{count}-{total}", post=True)
        if state == 'failed':
            raise RuntimeError("Fixture recorded an unexpected reload, order or result")
        if state == 'returned':
            mark(f'worker-done/{count}-{total}')
            print(f'RIVET P4 {run} complete: {count} rows; checksum {total}; {passes} passes')
            return
        time.sleep(0.15)
    mark('worker-timeout')
    raise RuntimeError("Companion did not finish inside the worker window")


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('run', type=int, choices=(1, 2, 3))
    p.add_argument('--port', type=int, default=8764)
    args = p.parse_args()
    try:
        work(args.run, args.port)
    except (OSError, URLError, RuntimeError) as e:
        raise SystemExit(str(e))

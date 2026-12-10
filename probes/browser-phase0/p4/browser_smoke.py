#!/usr/bin/env python3
"""Optional desktop UI smoke. Only Android's foreground observations are simulated."""
import argparse
import json
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

from fixture import STEPS, answer

HERE = Path(__file__).resolve().parent


def main():
    from playwright.sync_api import sync_playwright
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--chromium', help='optional path to a local Chrome headless executable')
    args = p.parse_args()
    local = build_opener(ProxyHandler({}))
    with tempfile.TemporaryDirectory() as tmp, sync_playwright() as pw:
        events = Path(tmp) / 'events.jsonl'
        serve = subprocess.Popen([sys.executable, str(HERE/'fixture.py'), str(events), '--port', '0'],
                                 stdout=subprocess.PIPE, text=True)
        try:
            base = re.search(r'http://127\.0\.0\.1:\d+', serve.stdout.readline())[0]
            port = base.rsplit(':', 1)[1]
            browser = pw.chromium.launch(headless=True, executable_path=args.chromium)
            try:
                page = browser.new_page(viewport={'width':390, 'height':800})
                page.set_default_timeout(8000)
                for n in (1,2,3):
                    worker = subprocess.Popen([sys.executable,str(HERE/'rivet_work.py'),str(n),'--port',port],
                                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
                    try:
                        until = time.monotonic()+5
                        while f'"run": {n}' not in events.read_text() and time.monotonic()<until:
                            time.sleep(.02)
                        page.goto(f'{base}/run/{n}')
                        page.get_by_role('button', name='Sort inventory').click()
                        until = time.monotonic()+7
                        while time.monotonic()<until:
                            pulses = [json.loads(line) for line in events.read_text().splitlines()]
                            if sum(r.get('kind')=='worker-progress' and r['run']==n for r in pulses) >= 2:
                                break
                            time.sleep(.1)
                        page.get_by_role('button', name='Confirm result').click()
                        page.wait_for_function("document.querySelector('#status').textContent.includes('Visit Rivet')")
                        assert page.get_by_role('row').count() == 4097
                        assert answer(n) in page.locator('#status').inner_text()
                        for target in ('rivet', 'companion'):
                            with local.open(Request(f'{base}/observe/{n}/{target}', method='POST')) as observation:
                                assert observation.read() == b'OK'
                        page.get_by_role('button', name='Finish after return').click()
                        page.wait_for_function("document.querySelector('#status').textContent.includes('Complete:')")
                        out = worker.communicate(timeout=8)[0]
                        assert worker.returncode == 0 and f'RIVET P4 {n} complete:' in out, out
                        print(f'run {n}: 4,096 rendered rows; {answer(n)}; same page finished; worker exited 0')
                    finally:
                        if worker.poll() is None:
                            worker.kill(); worker.communicate()
                rows = [json.loads(s) for s in events.read_text().splitlines()]
                steps = [r for r in rows if r.get('kind') != 'worker-progress']
                assert [r['event'] for r in steps] == list(STEPS)*3 and all(r['accepted'] for r in steps)
                for n in (1,2,3):
                    counters=[r['passes'] for r in rows if r.get('kind')=='worker-progress' and r['run']==n]
                    assert len(counters)>=2 and counters==sorted(set(counters))
            finally:
                browser.close()
        finally:
            serve.terminate(); serve.wait(timeout=4); serve.stdout.close()
    print('Desktop synthetic flows only. No Android device, process cost or P4 PASS.')


if __name__ == '__main__':
    main()

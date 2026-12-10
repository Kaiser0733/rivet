#!/usr/bin/env python3
"""Summarize the three recordings for review. The operator signs the device verdict."""
import argparse
import hashlib
import json
import re
from pathlib import Path

from fixture import STEPS
from sampling import COMPANION, PACKAGES, RIVET


def read_rows(path):
    return [json.loads(s) for s in path.read_text().splitlines() if s.strip()]


def has_page_and_worker(sample):
    content = re.compile(re.escape(COMPANION) + r':(?:sandboxed_tab|isolatedTab)_disable_art_image_\d+$')
    renderer = any(COMPANION in p['owners'] and content.fullmatch(p['name']) for p in sample['processes'])
    worker = any(RIVET in p['owners'] and any((name or '').split('/')[-1] in ('libpython3.so', 'python3', 'python3.12')
                 for name in (p['name'], p.get('ps_name'))) for p in sample['processes'])
    return renderer and worker


def review(run, events, rows, plan, digest):
    pulses = [e for e in events if e['run'] == run and e.get('kind') == 'worker-progress']
    events = [e for e in events if e['run'] == run and e.get('kind') != 'worker-progress']
    notes, failures = [], []
    if not rows or rows[0].get('plan_sha256') != digest or rows[0]['kind'] != 'begin' or rows[-1]['kind'] != 'end':
        notes.append('missing, incomplete or differently locked recording')
    if [e['event'] for e in events] != list(STEPS) or not all(e['accepted'] for e in events):
        notes.append('workload sequence incomplete/rejected; check unexpected reload, wrong result or setup')
    if any(e.get('source') != 'adb-foreground' for e in events if e['event'] in ('hidden','shown')):
        notes.append('missing Android foreground evidence')
    if len({e['page'] for e in events}) != 1 or sum(e['event'] == 'load' for e in events) != 1:
        notes.append('no single uninterrupted page; retain load evidence')
    if events and rows and (rows[0]['t'] > events[0]['t'] or rows[-1]['t'] < events[-1]['t']):
        notes.append('worker interval not bracketed by recording')
    if not plan['limit_kib']:
        notes.append('no predeclared ceiling; no budget verdict')
    if any(r['kind'] == 'error' for r in rows):
        notes.append('measurement or Android lifecycle stream error')

    times = {e['event']: e['t'] for e in events if e['accepted']}
    samples = [r for r in rows if r['kind'] == 'sample']
    valid = [s for s in samples if s['combined_kib'] is not None and not s['issues']]
    measured = [s for s in valid if all(any(p['name'] == pkg for p in s['processes']) for pkg in PACKAGES)]
    peak = max((s['combined_kib'] for s in measured), default=None)
    if peak is None:
        notes.append('no complete two-app sample')
    elif plan['limit_kib'] is not None and peak >= plan['limit_kib']:
        failures.append('observed combined PSS met or exceeded the strict ceiling')
    active = [s for s in samples if times.get('ready', float('inf')) <= s['t'] and s['end'] <= times.get('returned', 0)]
    if not active or any(s not in measured for s in active):
        notes.append('missing two-app coverage or roster changed during the active page')
    working = [s for s in measured if s.get('foreground') == 'companion' and times.get('start', float('inf')) <= s['t'] and s['end'] <= times.get('done', 0)]
    if not any(s.get('foreground') == 'rivet' and times.get('done', float('inf')) <= s['t'] and s['end'] <= times.get('shown', 0) for s in measured):
        notes.append('no complete two-app sample during the visit back to Rivet')
    if not any(times.get('worker-done', float('inf')) <= s['t'] for s in measured):
        notes.append('no final two-app sample after worker completion')
    overlap = [p for p in pulses if working and working[0]['t'] <= p['t'] <= working[-1]['end']]
    if len(overlap) < 2 or any(b['passes'] <= a['passes'] for a, b in zip(overlap, overlap[1:])):
        notes.append('cannot prove Rivet advanced during the foreground companion work')
    if len(working) < 2:
        notes.append('need two complete samples while the sorted inventory is held')
    if working and not all(has_page_and_worker(s) for s in working):
        notes.append('check renderer/worker names against service records and PPIDs; do not count unknown coverage')
    life = [r for r in rows if r['kind'] == 'lifecycle']
    for pkg in PACKAGES:
        launches = [r for r in life if r['name'] == pkg and r['event'] == 'am_proc_start']
        if len(launches) != 1:
            notes.append(f'{pkg}: expected one recorded cold start, found {len(launches)}')
        main_pids = {p['pid'] for s in measured for p in s['processes'] if p['name'] == pkg}
        if len(main_pids) > 1:
            failures.append(f'{pkg}: main PID changed')
    for r in life:
        if r['event'] == 'am_proc_start':
            continue
        if r['name'] in PACKAGES:
            failures.append(f"{r['event']} for main PID {r['pid']} ({r['name']})")
        else:
            notes.append(f"inspect {r['event']} for child PID {r['pid']} ({r['name']})")
    return dict(run=run, combined_sampled_peak_kib=peak, complete_two_app_samples=len(measured),
                during_sort_hold=len(working), overlapping_worker_pulses=len(overlap), failure_evidence=failures, needs_review=notes)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('directory', type=Path)
    d = p.parse_args().directory
    plan = (d / 'plan.json').read_bytes()
    events = read_rows(d / 'fixture.jsonl')
    for n in (1, 2, 3):
        file = d / f'run-{n}.jsonl'
        rows = read_rows(file) if file.exists() else []
        print(json.dumps(review(n, events, rows, json.loads(plan), hashlib.sha256(plan).hexdigest()), indent=2))
    print('No automatic PASS. Check RESULT.md, the exact build, weakest target and manual observations.')


if __name__ == '__main__':
    main()

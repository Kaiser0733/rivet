#!/usr/bin/env python3
"""Collect measurements, not an automatic P4 PASS."""
import argparse
import hashlib
import json
import re
import subprocess
import sys
import threading
import time
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

from sampling import PACKAGES, event_line, sample


class Device:
    def __init__(self, serial):
        self.adb = ['adb', '-s', serial]

    def shell(self, *args):
        proc = subprocess.run(self.adb + ['shell', *args], text=True, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, timeout=25)
        if proc.returncode:
            raise RuntimeError(f'adb {args[0]} failed ({proc.returncode})')
        return proc.stdout


def installed(dev, pkg):
    paths = dev.shell('pm', 'path', pkg).splitlines()
    if not paths or not all(p.startswith('package:/') for p in paths):
        raise ValueError(f'{pkg} is not installed')
    parts = []
    for path in paths:
        path = path.removeprefix('package:').strip()
        if not re.fullmatch(r'/[\w/+.=~:-]+\.apk', path):
            raise ValueError('Unrecognized APK path')
        size = int(dev.shell('stat', '-c', '%s', path))
        digest = dev.shell('sha256sum', path).split()[0]
        if not re.fullmatch(r'[a-f0-9]{64}', digest) or size <= 0:
            raise ValueError(f'Cannot verify {pkg} APK')
        parts.append(dict(apk=Path(path).name, bytes=size, sha256=digest))
    dump = dev.shell('dumpsys', 'package', pkg)
    flags = re.findall(r'^\s*(?:flags|pkgFlags)=\[([^\]]+)]', dump, re.M)
    if not flags:
        raise ValueError(f'Cannot determine debug flag for {pkg}')
    if any('DEBUGGABLE' in s.split() for s in flags):
        raise ValueError(f'{pkg} is debuggable; do not score it')
    return dict(package=pkg, debuggable=False, apks=parts, apk_bytes=sum(x['bytes'] for x in parts))


def inventory(dev):
    props = {key: dev.shell('getprop', key).strip() for key in ('ro.product.model', 'ro.build.fingerprint',
             'ro.build.version.sdk', 'ro.product.cpu.abi', 'ro.config.low_ram', 'ro.kernel.qemu', 'ro.boot.qemu')}
    if any(props[x] == '1' for x in ('ro.kernel.qemu', 'ro.boot.qemu')):
        raise ValueError('An emulator cannot score P4')
    ram = re.search(r'^MemTotal:\s+(\d+) kB', dev.shell('cat', '/proc/meminfo'), re.M)
    if not ram:
        raise ValueError('Could not read physical MemTotal')
    return dict(properties=props, memtotal_kib=int(ram[1]), packages=[installed(dev, p) for p in PACKAGES])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='cmd', required=True)
    for name in ('plan', 'record'):
        opts = sub.add_parser(name)
        opts.add_argument('directory', type=Path, help='local evidence folder')
        opts.add_argument('--serial', required=True, help='explicit adb device serial (not written to evidence)')
        if name == 'plan':
            opts.add_argument('--target', required=True, help='owner-designated weakest handset label')
            opts.add_argument('--limit-kib', required=True, help='approved strict combined PSS ceiling, or UNSET')
        else:
            opts.add_argument('run', type=int, choices=(1, 2, 3))
            opts.add_argument('--fixture-port', type=int, default=8764)
    args = p.parse_args()
    dev = Device(args.serial)
    directory = args.directory
    plan = directory / 'plan.json'
    if args.cmd == 'plan':
        if args.limit_kib != 'UNSET' and not re.fullmatch(r'[1-9]\d*', args.limit_kib):
            p.error('--limit-kib must be a positive integer or UNSET')
        data = dict(t=time.time(), target=args.target, limit_kib=None if args.limit_kib == 'UNSET' else int(args.limit_kib),
                    device=inventory(dev))
        directory.mkdir(parents=True, exist_ok=True)
        with plan.open('x') as f:
            json.dump(data, f, indent=2)
            f.write('\n')
        print(f'Plan locked: {plan}. UNSET means unscored.' if data['limit_kib'] is None else f'Plan locked: {plan}')
        return
    plan_bytes = plan.read_bytes()
    locked = json.loads(plan_bytes)
    if inventory(dev) != locked['device']:
        raise ValueError('Device or installed APK set differs from the locked plan')
    record(dev, directory / f'run-{args.run}.jsonl', hashlib.sha256(plan_bytes).hexdigest(), args.run, args.fixture_port)


def record(dev, path, digest, run, fixture_port):
    fixture = build_opener(ProxyHandler({}))
    cutoff = float(dev.shell('date', '+%s.%N').strip())
    tags = ['am_proc_start', 'am_proc_died', 'am_kill', 'am_crash', 'am_anr']
    with path.open('x') as out:
        lock = threading.Lock()

        def write(row):
            with lock:
                print(json.dumps(row, separators=(',', ':')), file=out, flush=True)

        write(dict(kind='begin', t=time.time(), plan_sha256=digest))
        watcher = subprocess.Popen(dev.adb + ['logcat', '-b', 'events', '-v', 'epoch', '-T', '1',
                                   *(x + ':V' for x in tags), '*:S'], text=True, stdout=subprocess.PIPE,
                                   stderr=subprocess.DEVNULL, errors='replace', start_new_session=True)
        stopping = threading.Event()

        def lifecycle():
            for line in watcher.stdout:
                row = event_line(line)
                if row and row['device_t'] >= cutoff:
                    write(row)
            if not stopping.is_set():
                write(dict(kind='error', t=time.time(), reason='Android event stream ended early'))

        reader = threading.Thread(target=lifecycle, daemon=True)
        reader.start()
        print('Recording. Open Rivet, then run the workload. Ctrl-C after the final sample.', flush=True)
        try:
            while True:
                try:
                    row = sample(dev.shell)
                    write(row)
                    if row['foreground'] in ('rivet', 'companion') and row['combined_kib'] is not None:
                        url = f"http://127.0.0.1:{fixture_port}/observe/{run}/{row['foreground']}"
                        with fixture.open(Request(url, method='POST'), timeout=2) as response:
                            response.read(10)
                    names = ', '.join(f"{p['pid']}:{p['name']}" for p in row['processes'])
                    print(f"{row['combined_kib']} KiB | {row['foreground']} | {names} | {', '.join(row['issues'])}", flush=True)
                except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as e:
                    write(dict(kind='error', t=time.time(), reason=str(e)))
                    print(f'Sample unavailable: {e}', file=sys.stderr)
                time.sleep(1)
        except KeyboardInterrupt:
            pass
        finally:
            stopping.set()
            watcher.terminate()
            watcher.wait(timeout=5)
            reader.join(timeout=5)
            write(dict(kind='end', t=time.time()))


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as exc:
        raise SystemExit(str(exc))

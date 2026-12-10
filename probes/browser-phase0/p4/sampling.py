"""Scoped PSS samples. Missing or moving processes are evidence gaps, not zeroes."""
import re
import time

RIVET = 'com.kaiser.rivet'
COMPANION = 'online.vastraalabs.rivet.probe.p1'
PACKAGES = (RIVET, COMPANION)
HEADER = re.compile(r'^\*\* MEMINFO in pid (\d+) \[([^\]]+)] \*\*', re.M)
PSS = re.compile(r'^\s*TOTAL(?: PSS)?:\s*([\d,]+)\b', re.M)
SERVICE = re.compile(r'\bapp=ProcessRecord\{[^\s}]+ (\d+):([^/\s}]+)')


def meminfo(output):
    if re.search(r'^No process found for:', output, re.M):
        return {}
    parts = HEADER.split(output)[1:]
    if not parts:
        raise ValueError('No per-PID meminfo headers')
    result = {}
    for pid, name, body in zip(parts[::3], parts[1::3], parts[2::3]):
        match = PSS.search(body)
        if not match or int(match[1].replace(',', '')) <= 0:
            raise ValueError(f'Missing or zero total PSS for PID {pid}')
        result[int(pid)] = (name, int(match[1].replace(',', '')))
    return result


def roster(output):
    lines = output.strip().splitlines()
    if not lines or lines[0].split() != ['PID', 'PPID', 'NAME']:
        raise ValueError('Expected ps -A -o PID,PPID,NAME')
    entries = {}
    for line in lines[1:]:
        pid, parent, name = line.strip().split(None, 2)
        entries[int(pid)] = (int(parent), name)
    return entries


def belongs(name, pkg):
    return name == pkg or name.startswith(pkg + ':')


def owned(tree, linked):
    owners = {pid: set(pkg for pkg in PACKAGES if belongs(name, pkg)) | linked.get(pid, set())
              for pid, (_, name) in tree.items()}
    owners = {pid: p for pid, p in owners.items() if p}
    while True:
        children = {pid: owners[parent].copy() for pid, (parent, _) in tree.items()
                    if pid not in owners and parent in owners}
        if not children:
            return owners
        owners.update(children)


def foreground(shell):
    # Only resumed-activity lines leave dumpsys; unrelated app names are not kept in the record.
    out = shell("dumpsys activity activities | grep -E '(topResumedActivity|mResumedActivity|ResumedActivity)[:=]' | head -30")
    top = [line for line in out.splitlines() if 'topResumedActivity' in line] or out.splitlines()
    labels = set()
    for line in top:
        m = re.search(r'\bu\d+\s+([a-zA-Z0-9._]+)/', line)
        if m:
            labels.add({RIVET:'rivet', COMPANION:'companion'}.get(m[1], 'other'))
    return next(iter(labels)) if len(labels) == 1 else 'unknown'


def sample(shell):
    started = time.time()
    front = foreground(shell)
    before = roster(shell('ps', '-A', '-o', 'PID,PPID,NAME'))
    measured, linked, sources = {}, {}, {}
    problems = []

    def link(pid, pkg, source):
        linked.setdefault(pid, set()).add(pkg)
        sources.setdefault(pid, set()).add(source)

    for pkg in PACKAGES:
        # An isolated service may not use its client's UID, prefix or parent PID.
        services = shell('dumpsys', 'activity', 'services', pkg)
        if 'ACTIVITY MANAGER SERVICES' not in services:
            raise ValueError(f'Cannot inspect service owners for {pkg}')
        for pid, _ in SERVICE.findall(services):
            link(int(pid), pkg, 'service')
        for pid, (name, pss) in meminfo(shell('dumpsys', 'meminfo', '-s', '--local', '--package', pkg)).items():
            link(pid, pkg, 'package')
            if pid in measured and measured[pid][0] != name:
                problems.append(f'PID {pid} changed name between package dumps')
            measured.setdefault(pid, (name, pss))

    initial = owned(before, linked)
    for pid in sorted(initial.keys() - measured.keys()):
        extra = meminfo(shell('dumpsys', 'meminfo', '-s', '--local', str(pid)))
        if pid in extra:
            measured[pid] = extra[pid]
        else:
            problems.append(f'No PSS for PID {pid}')
    after = roster(shell('ps', '-A', '-o', 'PID,PPID,NAME'))
    final = owned(after, linked)
    if initial != final or any(before.get(p) != after.get(p) for p in set(initial) | set(final) | set(measured)):
        problems.append('Owned process roster changed during sample')
    if set(measured) != set(initial) or set(measured) != set(final):
        problems.append('PSS coverage differs from the owned roster')

    rows = []
    for pid, (name, pss) in sorted(measured.items()):
        owners = initial.get(pid, set()) | final.get(pid, set()) | linked.get(pid, set())
        rows.append(dict(pid=pid, name=name, ps_name=before.get(pid, (None, None))[1],
                         ppid=before.get(pid, (None, None))[0], owners=sorted(owners),
                         via=sorted(sources.get(pid, {'ps/parent'})), pss_kib=pss))
    last_front = foreground(shell)
    return dict(kind='sample', t=started, end=time.time(), processes=rows, issues=problems,
                foreground=front if front == last_front else 'transition',
                combined_kib=sum(p['pss_kib'] for p in rows) if rows and not problems else None)


def event_line(line):
    m = re.search(r'^\s*(\d+\.\d+)\s+.*?\b(am_proc_start|am_proc_died|am_kill|am_crash|am_anr)\s*:\s*\[(.*)\]', line)
    if not m:
        return None
    fields = [s.strip() for s in m[3].split(',')]
    idx = 3 if m[2] == 'am_proc_start' else 2
    if len(fields) <= idx or not fields[1].isdigit():
        return None
    if not any(belongs(fields[idx], pkg) for pkg in PACKAGES):
        return None
    return dict(kind='lifecycle', t=time.time(), device_t=float(m[1]), event=m[2], pid=int(fields[1]), name=fields[idx])

#!/usr/bin/env python3
"""Run only the ADB lifecycle portion of a P5 trial on one USB handset."""

import argparse
import json
import re
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path


PKG = "online.vastraalabs.rivet.probe.p5"


def need(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def adb(*args):
    return subprocess.run(["adb", "-d", *args], check=True, capture_output=True, text=True,
                          timeout=30).stdout.strip()


def processes():
    found = {}
    for line in adb("shell", "ps", "-A", "-o", "PID,NAME").splitlines():
        row = line.split(None, 1)
        if len(row) == 2 and row[0].isdigit() and (row[1] == PKG or row[1].startswith(PKG + ":")):
            found[row[1]] = int(row[0])
    return found


def foreground():
    for service, flags in (("window", "windows"), ("activity", "activities")):
        for line in adb("shell", "dumpsys", service, flags).splitlines():
            if not re.search(r"mCurrentFocus=|(?:topResumedActivity|mResumedActivity)[:=]", line):
                continue
            match = re.search(r"\bu\d+\s+([\w.]+)/", line)
            if match:
                return match[1]
    raise RuntimeError("Could not determine the foreground app; do not score this run.")


def until(check, why, seconds=15):
    end = time.monotonic() + seconds
    while True:
        if check():
            return
        need(time.monotonic() < end, why)
        time.sleep(.5)


def stage(path, phase):
    rows = [json.loads(row) for row in path.read_text().splitlines()]
    need(rows and rows[0].get("event") == "ready", "Not a P5 origin ledger.")
    boundaries = [e["phase"] for e in rows if e["event"] == "operator-boundary"]
    need(boundaries and boundaries[-1] == phase, f"Origin must be in {phase}.")
    need(not any(e["event"] in ("incomplete", "operator-result") for e in rows),
         "The origin trial is closed.")
    return rows[0]


def background_call(action, include_stopped):
    flags = ["--include-stopped-packages"] if include_stopped else []
    out = adb("shell", "am", "broadcast", "--user", "current", *flags, "-n",
              PKG + "/.BackgroundRestore", "-a", PKG + "." + action)
    match = re.search(r'result=-1, data="cold=(true|false) pid=(\d+) run=([a-f0-9]{16}) '
                      r'restore_calls=(\d+) gecko_ack=(\d+) selected_slot=(\d+)"', out)
    need(match, "No successful ordered reply from the fixture receiver.")
    cold, pid, run, calls, ack, slot = match.groups()
    return cold == "true", int(pid), run, int(calls), int(ack), int(slot)


def cycle(ledger, record):
    meta = stage(ledger, "kill")
    trial, run = meta["trial"], meta["run"]
    force = trial != 2
    need(adb("get-state") == "device", "No single authorized USB device.")
    for key in ("ro.kernel.qemu", "ro.boot.qemu"):
        need(adb("shell", "getprop", key) != "1", "An emulator is not the phone trial.")
    home = adb("shell", "cmd", "package", "resolve-activity", "--brief", "--user", "current",
               "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
    home = home.splitlines()[-1].split("/")[0]
    need(re.fullmatch(r"[\w.]+", home) and home != PKG, "Set a single default Home launcher.")
    need(foreground() == PKG, "P5 must be in front after the operator cut.")
    before = processes()
    need(PKG in before, "No fixture process to kill.")
    record("before", run=run, trial=trial, mode="force-stop" if force else "am-kill",
           old_main_pid=before[PKG], package_processes=len(before))

    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    until(lambda: foreground() == home, "Home did not take focus.")
    adb("shell", "am", "force-stop" if force else "kill", "--user", "current", PKG)
    until(lambda: not processes(), "Package processes survived; no proven kill.", seconds=20)
    need(foreground() == home, "Home lost focus.")
    record("killed", remaining_package_processes=0)
    input("Type background in the origin console, then press Enter here: ")
    stage(ledger, "background")
    need(not processes(), "A process restarted before the background test.")
    cold, pid, restored_run, calls, _, slot = background_call("COLD_RESTORE", force)
    planned_slot = 1 if meta["expected_active"] == "A" else 2
    need(cold and pid != before[PKG] and restored_run == run and calls == 2 and slot == planned_slot,
         "Cold background receipt, two restores, new PID, run or selected slot did not match.")
    record("background-start", new_main_pid=pid, restore_calls=calls, slot=slot)

    start = time.monotonic()
    samples = 0
    while True:
        need(foreground() == home and processes().get(PKG) == pid,
             "Home lost focus or the background process changed.")
        cold_now, now, rid, calls, ack, current = background_call("RESTORE_STATUS", False)
        need(not cold_now and now == pid and rid == run and current == slot and calls == 2,
             "The background restore did not survive the status check.")
        samples += 1
        elapsed = time.monotonic() - start
        if elapsed >= 30 and ack == 2:
            break
        need(elapsed < 60, "No matching Gecko state acknowledgments for both tabs in 60 s.")
        time.sleep(2)
    record("background-observed", new_main_pid=pid, home_samples=samples,
           seconds=round(elapsed, 1), gecko_ack=ack)
    input("Type foreground in the origin console, then press Enter here: ")
    stage(ledger, "foreground")
    need(foreground() == home and processes().get(PKG) == pid, "Background ended before handoff.")
    adb("shell", "am", "start", "--user", "current", "-W", "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER", "-n", PKG + "/.ProbeActivity")
    until(lambda: foreground() == PKG, "P5 did not take focus.")
    need(processes().get(PKG) == pid, "Foreground opened in a different process.")
    record("foreground-open", new_main_pid=pid, note="Lifecycle observed; origin result still required.")
    print("Read the selected tab before switching. Finish the marker checks in the origin console.")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("origin", type=Path, help="active origin JSONL after the cut")
    p.add_argument("--out", required=True, type=Path, help="new ADB evidence file")
    a = p.parse_args()
    with a.out.open("x") as file:
        def record(event, **fields):
            row = dict(utc=datetime.now(timezone.utc).isoformat(), event=event, **fields)
            file.write(json.dumps(row) + "\n")
            file.flush()

        try:
            cycle(a.origin, record)
        except (OSError, ValueError, IndexError, RuntimeError, EOFError,
                subprocess.SubprocessError, KeyboardInterrupt) as error:
            record("incomplete", reason=str(error))
            p.exit(1, str(error) + "\n")


if __name__ == "__main__":
    main()

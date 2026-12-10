#!/usr/bin/env python3
"""Cross-check the origin and ADB records; neither file alone is a trial."""

import argparse
import json
from datetime import datetime
from pathlib import Path


def need(ok, reason):
    if not ok:
        raise ValueError(reason)


def utc(row):
    return datetime.fromisoformat(row["utc"])


def read(path):
    return [json.loads(row) for row in path.read_text().splitlines()]


def check(number, origin, device):
    active = "A" if number == 2 else "B"
    other = "B" if active == "A" else "A"
    need(origin and origin[0]["event"] == "ready", "missing origin")
    meta = origin[0]
    need(meta["trial"] == number and meta["expected_active"] == active, "wrong origin trial")
    need([e["event"] for e in device] ==
         ["before", "killed", "background-start", "background-observed", "foreground-open"],
         "incomplete handset cycle")
    old, killed, bg, watched, fg = device
    need(old["run"] == meta["run"] and old["trial"] == number, "handset run does not match origin")
    need(old["mode"] == ("am-kill" if number == 2 else "force-stop") and
         old["package_processes"] > 0 and killed["remaining_package_processes"] == 0, "no proven kill")
    need(old["old_main_pid"] != bg["new_main_pid"] == watched["new_main_pid"] == fg["new_main_pid"],
         "process continuity mismatch")
    need(bg["restore_calls"] == 2 and bg["slot"] == (1 if active == "A" else 2) and
         watched["gecko_ack"] == 2 and watched["seconds"] >= 30 and watched["home_samples"] >= 2,
         "no two-tab background restore with Home in front")
    need(all(utc(x) <= utc(y) for x, y in zip(device, device[1:])), "out-of-order handset receipts")
    edges = [e for e in origin if e["event"] == "operator-boundary"]
    need([e["phase"] for e in edges] == ["kill", "background", "foreground"], "missing phase boundary")
    need(utc(edges[0]) <= utc(old) <= utc(killed) <= utc(edges[1]) <= utc(bg) <= utc(watched)
         <= utc(edges[2]) <= utc(fg), "origin and handset clocks do not bracket the cycle")
    need(sum(e["event"] == "login-issued" for e in origin) == 1 and not any(
        e["event"] in ("login-screen", "login-post", "unauthenticated") and e["phase"] != "setup"
        for e in origin), "lost account or new sign-in")
    result = origin[-1]
    need(result["event"] == "operator-result" and result["result"] == "FIXTURE_MATCH" and
         result["selected"] == active and result["matched"], "missing matching phone observation")
    pages = {(e["tab"], e["marker"]) for e in origin if e["event"] == "page" and
             e["phase"] == "foreground" and e["account"] == meta["account"] and
             utc(fg) <= utc(e) <= utc(result)}
    need(result["first"] != result["other"] and (active, result["first"]) in pages and
         (other, result["other"]) in pages, "both authenticated markers must be served after UI reopened")
    return meta["run"]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("evidence", type=Path, help="directory with t1–t3 origin and device JSONL files")
    a = p.parse_args()
    runs = set()
    for n in (1, 2, 3):
        try:
            run = check(n, read(a.evidence / f"t{n}-origin.jsonl"), read(a.evidence / f"t{n}-device.jsonl"))
            need(run not in runs, "reused origin")
            runs.add(run)
            print(f"Trial {n}: paired evidence matches")
        except (OSError, ValueError, KeyError, IndexError, TypeError) as error:
            p.exit(1, f"Trial {n}: no verified 3/3 ({error})\n")
    print("3/3 paired records. Score a phone PASS only with the physical observations in README.")


if __name__ == "__main__":
    main()

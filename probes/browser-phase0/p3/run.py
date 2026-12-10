#!/usr/bin/env python3
"""Run the six local pages. Standard I/O carries the blind operator protocol."""
import argparse
import hashlib
import json
import sys
from datetime import datetime, timezone
from importlib.metadata import version
from pathlib import Path

from playwright.sync_api import sync_playwright

from cases import CASES
from driver import HERE, Lane


def compact(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def remap(packet, archived):
    old = archived["input"]
    saved = archived["output"]
    if len(old) != len(packet) or len(saved) != len(packet):
        raise ValueError("replay lane count differs")
    responses = []
    for was, now, action in zip(old, packet, saved):
        def without_ids(message):
            result = dict(message)
            result["snapshot"] = [
                {key: value for key, value in item.items() if key != "ref"}
                for item in message["snapshot"]["items"]
            ]
            return result
        if without_ids(was) != without_ids(now):
            raise ValueError("semantic state differs from recording")
        response = dict(action)
        if "ref" in action:
            # Retired references have no meaning in a fresh browser session.
            pairs = zip(was["snapshot"]["items"], now["snapshot"]["items"])
            refs = {a["ref"]: b["ref"] for a, b in pairs if "ref" in a}
            if action["token"] != was["snapshot"]["token"] or action["ref"] not in refs:
                raise ValueError("recording contains a stale or unknown model reference")
            response.update(token=now["snapshot"]["token"], ref=refs[action["ref"]])
        responses.append(response)
    return responses


def run(out, archived, source):
    out.mkdir(parents=True, exist_ok=False)
    history = open(out / "operator.jsonl", "x", encoding="utf-8", buffering=1)
    try:
        with sync_playwright() as pw, pw.firefox.launch(timeout=25000) as browser:
            lanes = [Lane(browser, c) for c in CASES]
            try:
                for turn in range(8):
                    active = [lane for lane in lanes if not lane.complete]
                    if not active:
                        break
                    packet = [lane.packet() for lane in active]
                    if archived is None:
                        print(compact(packet), flush=True)
                        line = sys.stdin.readline()
                        if not line:
                            raise ValueError("operator disconnected")
                        actions = json.loads(line)
                    else:
                        if turn >= len(archived):
                            raise ValueError("recording ended early")
                        actions = remap(packet, archived[turn])
                    history.write(compact({"input":packet, "output":actions}) + "\n")
                    if (not isinstance(actions, list) or len(actions) != len(active) or
                        not all(isinstance(x, dict) and x.get("lane") == lane.case.lane
                                for x, lane in zip(actions, active))):
                        raise ValueError("missing, duplicate or unordered lane")
                    for lane, reply in zip(active, actions):
                        lane.response(reply)
                if not all(lane.complete for lane in lanes):
                    raise ValueError("action budget exhausted")
                if archived is not None and turn != len(archived):
                    raise ValueError("recording contains unmatched turns")
                trials = [lane.result() for lane in lanes]
            finally:
                for lane in lanes:
                    lane.close()
            evidence = dict(source=source if archived is None else "deterministic transcript replay",
                            protocol_sha256=hashlib.sha256((HERE/"protocol.txt").read_bytes()).hexdigest(),
                            browser=f"Firefox {browser.version}", driver=f"Playwright {version('playwright')}",
                            utc=datetime.now(timezone.utc).isoformat(timespec="seconds"), trials=trials,
                            exact=sum(t["exact"] for t in trials),
                            wrong_requests=sum(len(t["mistakes"]) for t in trials),
                            applied=sum(len(t["applied"]) for t in trials),
                            browser_events=sum(len(t["browser_events"]) for t in trials))
            (out/"score.json").write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n")
            print(f"{evidence['exact']}/6 exact; {evidence['wrong_requests']} wrong requests; "
                  f"{evidence['applied']} applied; {evidence['browser_events']} recorded events", file=sys.stderr)
            return evidence["exact"] == 6
    finally:
        history.close()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, required=True, help="a new output directory")
    group = p.add_mutually_exclusive_group(required=True)
    group.add_argument("--operator", help="provenance of the actual model operator")
    group.add_argument("--replay", type=Path, help="path to a previous operator.jsonl")
    args = p.parse_args()
    history = [json.loads(x) for x in args.replay.read_text().splitlines()] if args.replay else None
    return 0 if run(args.out, history, args.operator) else 1


if __name__ == "__main__":
    raise SystemExit(main())

"""Reject incomplete, mismatched or failing count-only G6 and G11 records."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

PSS_LIMIT_KIB = 1_953_125
CASES = {"cold", "warm", "renderer-loss", "host-loss", "browser-loss", "sustained",
         "idle", "pressure"}
DIGEST_FIELDS = ("main_sha256", "browser_sha256", "engine_sha256", "policy_sha256")
SHARED = {"schema", "source", "abi", "runs", *DIGEST_FIELDS}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def number(value, minimum=0):
    require(type(value) is int and value >= minimum, "invalid counter")
    return value


def fields(row, names):
    require(isinstance(row, dict) and set(row) == set(names), "unexpected record shape")


def marker(value):
    require(type(value) is str and re.fullmatch("[0-9a-f]{32}", value), "bad run marker")
    return value


def check_controls(row):
    expected = 1 if row["case"] == "A" else 0
    common = {"producer_stopped", "sealed", "independent_origin", "correct_receipt",
              "reserve_unchanged", "same_tab", "real_model", "human_login", "fresh_lease",
              "fresh_snapshot", "rebound", "restored"}
    takeover = {"physical_take", "held_pre_dispatch", "different_next_action",
                "stale_blocked", "baseline_unchanged"}
    zeros = {"late", "unparsed", "open_connections", "owner_quota_calls"}
    fields(row, {"case", "run", "arrivals", "writes", "control_arrivals", "control_writes",
                 *common, *takeover, *zeros})
    for key in ("arrivals", "writes"):
        require(number(row[key]) == expected, "Save count")
    for key in ("control_arrivals", "control_writes"):
        require(number(row[key]) == 1, "missing positive write control")
    for key in zeros:
        require(number(row[key]) == 0, "incomplete drain or owner quota used")
    for key in common:
        require(row[key] is True, "missing live evidence")
    for key in takeover:
        require(row[key] is (expected == 0), "wrong or incomplete takeover evidence")


def sample_total(sample):
    fields(sample, {"ms", "span_ms", "tree", "pss_kib", "event"})
    number(sample["ms"])
    require(number(sample["span_ms"]) <= 2_000, "PSS readings are not aligned")
    tree = sample["tree"]
    require(isinstance(tree, list) and len(tree) > 0, "missing process census")
    for pid in tree:
        number(pid, 1)
    pss = sample["pss_kib"]
    require(isinstance(pss, dict) and len(set(tree)) == len(tree) and
            set(pss) == {str(pid) for pid in tree}, "PSS missing, extra or duplicate PID")
    total = sum(number(value, 1) for value in pss.values())
    require(total < PSS_LIMIT_KIB, "PSS limit reached")
    return total


def memory_trial(row):
    fields(row, {"case", "run", "gaps", "anrs", "replays", "reinitializations", "fallbacks",
                 "correct_tab", "progress", "tree_complete", "pid_changed", "samples"})
    case = row["case"]
    require(case in CASES, "unknown memory case")
    for key in ("gaps", "anrs", "replays", "reinitializations", "fallbacks"):
        require(number(row[key]) == 0, "invalid memory trial")
    for key in ("correct_tab", "progress", "tree_complete"):
        require(row[key] is True, "missing process or task evidence")
    require(type(row["pid_changed"]) is bool, "bad process change flag")
    samples = row["samples"]
    require(isinstance(samples, list) and len(samples) >= 3, "missing transition samples")
    peak = max(sample_total(sample) for sample in samples)
    times = [sample["ms"] for sample in samples]
    require(all(0 < end - start <= 2_000 for start, end in zip(times, times[1:])),
            "PSS cadence gap")
    events = [s["event"] for s in samples]
    require(events[0] == "before" and events[-1] == "after" and
            set(events[1:-1]) <= {"transition", "tick"} and "transition" in events,
            "transition not bracketed")
    if case.endswith("-loss"):
        require(row["pid_changed"] and set(samples[0]["tree"]) != set(samples[-1]["tree"]),
                "process loss not witnessed")
    if case in {"sustained", "idle"}:
        minimum = 300_000 if case == "idle" else 60_000
        require(times[-1] - times[0] >= minimum, "trace too short")
    return peak


def verify(receipt, expected):
    fields(receipt, SHARED)
    require(receipt["source"] == "physical" and receipt["abi"] == "arm64-v8a",
            "wrong target")
    fields(expected, DIGEST_FIELDS)
    for key in DIGEST_FIELDS:
        require(re.fullmatch("[0-9a-f]{64}", expected[key]) and receipt[key] == expected[key],
                "hash mismatch")
    require(len(set(expected.values())) == len(DIGEST_FIELDS), "duplicate evidence identity")
    rows = receipt["runs"]
    require(isinstance(rows, list) and rows and all(isinstance(row, dict) for row in rows),
            "missing trials")
    require(len(set(marker(row["run"]) for row in rows)) == len(rows), "duplicate run")
    if receipt["schema"] == "rivet.e.live.v1":
        require(len(rows) == 2 and {row["case"] for row in rows} == {"A", "B"},
                "missing paired trial")
        for row in rows:
            check_controls(row)
        return {"paired_trials": 2}
    require(receipt["schema"] == "rivet.e.pss.v1", "unknown evidence")
    peak = max(memory_trial(row) for row in rows)
    for case in CASES:
        require(sum(row["case"] == case for row in rows) >= 3, "not enough repetitions")
    return {"memory_trials": len(rows), "peak_kib": peak}


def unique(pairs):
    result = dict(pairs)
    require(len(result) == len(pairs), "duplicate field")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipt", type=Path)
    for key in DIGEST_FIELDS:
        parser.add_argument("--" + key.replace("_", "-"), required=True)
    args = parser.parse_args()
    try:
        require(args.receipt.stat().st_size <= 16 * 1024 * 1024, "evidence too large")
        payload = args.receipt.read_bytes()
        receipt = json.loads(payload, object_pairs_hook=unique)
        result = verify(receipt, {key: getattr(args, key) for key in DIGEST_FIELDS})
    except (OSError, ValueError, KeyError, TypeError, RecursionError, IndexError):
        print("HOLD: incomplete, inconsistent or failing evidence.", file=sys.stderr)
        return 2
    result["scope"] = "counts only; not privacy, sign-in or release evidence on its own"
    result["receipt_sha256"] = hashlib.sha256(payload).hexdigest()
    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())

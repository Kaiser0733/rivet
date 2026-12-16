#!/usr/bin/env python3
"""Compare one frozen source-level JUnit harness on two clean Git snapshots."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import xml.etree.ElementTree as ET


PARENT = "f33690189d7c19269a84de97689f42f70e6f8ec0"
WITNESS = "b234ff4fba4c3bff8099e705509aa7b82b22e93d"
HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
TESTS = Path("app/src/test/java/com/kaiser/rivet")
PACKAGE = "com.kaiser.rivet."
SHARED_ASSERTION = {"HTTP": "runScenario", "TITLE": "runScenario"}
# J01 has three assertSame calls; only the competing-begin check is this witness.
ASSERTION_LINE = {"J01": "(SessionRunRegistryTest.kt:25)"}


def git(*args):
    return subprocess.check_output(["git", "-C", str(REPO), *map(str, args)])


def rows(file):
    return [line.split("\t") for line in (HERE / file).read_text().splitlines()
            if line.strip() and not line.startswith("#")]


def sources():
    files = {}
    for name, ranges in rows("sources.tsv"):
        path = TESTS / (name + ".kt")
        if ranges.startswith("blob:"):
            files[path] = git("cat-file", "blob", ranges.removeprefix("blob:"))
            continue
        blob = git("show", f"{WITNESS}:{path}")
        if ranges == "*":
            files[path] = blob
            continue
        lines = blob.splitlines(keepends=True)
        keep = []
        for span in ranges.split(","):
            if span == "-1":
                if lines[-1].strip() != b"}":
                    raise ValueError(f"{name}: expected closing brace")
                keep.append(lines[-1])
                continue
            start, end = span.split(":")
            last = int(end) if end else len(lines)
            if not 1 <= int(start) <= last <= len(lines):
                raise ValueError(f"{name}: invalid interval {span}")
            keep.extend(lines[int(start) - 1:last])
        files[path] = b"".join(keep)
    for fixture in sorted((HERE / "fixtures").rglob("*.kt")):
        path = TESTS / fixture.relative_to(HERE / "fixtures")
        if path in files:
            raise ValueError(f"Duplicate fixture: {path}")
        files[path] = fixture.read_bytes()
    return files


def projection(ref, digests):
    digest = hashlib.sha256(b"rivet-batch-a-jit-input-v1\0")
    for entry in git("ls-tree", "-r", "-z", ref).split(b"\0"):
        if entry and not entry.split(b"\t", 1)[1].startswith(b"app/src/test/java/"):
            digest.update(entry + b"\0")
    for name, sha in sorted(digests.items()):
        digest.update(name.encode() + b"\0" + sha.encode() + b"\0")
    return digest.hexdigest()


def export(ref, dst):
    # Git archive excludes untracked files and local edits without touching any worktree.
    with tempfile.TemporaryFile() as stream:
        subprocess.run(["git", "-C", str(REPO), "archive", "--format=tar", ref, "--", ".",
                        ":(exclude)app/src/test/java/**"],
                       stdout=stream, check=True)
        stream.seek(0)
        with tarfile.open(fileobj=stream) as archive:
            archive.extractall(dst, filter="data")


def read_cases():
    cases = rows("cases.tsv")
    if len({r[0] for r in cases}) != len(cases) or len({r[1] for r in cases}) != len(cases):
        raise ValueError("Duplicate case id or test")
    return cases


def run_leg(ref, work, out, gradle, files, cases):
    export(ref, work)
    for path, data in files.items():
        full = work / path
        full.parent.mkdir(parents=True, exist_ok=True)
        full.write_bytes(data)
    command = [str(gradle) if gradle else "./gradlew", "--no-build-cache", ":app:testDebugUnitTest"]
    for _, method, _ in cases:
        command.extend(["--tests", PACKAGE + method])
    out.mkdir(parents=True)
    with (out / "gradle.log").open("wb") as log:
        result = subprocess.run(command, cwd=work, stdout=log, stderr=subprocess.STDOUT)
    print(f"{out.name}: Gradle exit {result.returncode}; log: {out / 'gradle.log'}", flush=True)
    observed = {}
    for xml in sorted((work / "app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
        data = xml.read_bytes()
        (out / xml.name).write_bytes(data)
        for test in ET.fromstring(data).iter("testcase"):
            key = f"{test.get('classname')}.{test.get('name')}"
            if key in observed:
                raise ValueError(f"Duplicate JUnit record: {key}")
            nonpasses = [el for el in test if el.tag in ("error", "failure", "skipped")]
            if len(nonpasses) > 1:
                raise ValueError(f"Multiple JUnit outcomes for {key}")
            failure = next(iter(nonpasses), None)
            if failure is None:
                observed[key] = {"outcome": "pass"}
            else:
                trace = failure.text or ""
                frames = [line.strip() for line in trace.splitlines()
                          if ".kt:" in line and test.get("classname") in line]
                observed[key] = {"outcome": failure.tag, "type": failure.get("type", ""),
                                 "message": failure.get("message", ""), "test_frame": next(iter(frames), ""),
                                 "method_on_stack": any(test.get("name") in f for f in frames)}
    return result.returncode, observed


def evaluate(cases, parent, candidate):
    rows = []
    wanted = {PACKAGE + name for _, name, _ in cases}
    unexpected = sorted((set(parent) | set(candidate)) - wanted)
    for id_, name, marker in cases:
        p = parent.get(PACKAGE + name, {"outcome": "missing"})
        c = candidate.get(PACKAGE + name, {"outcome": "missing"})
        if c["outcome"] != "pass":
            verdict = "candidate-not-green"
        elif marker == "PASS" and p["outcome"] == "pass":
            verdict = "control"
        elif (marker != "PASS" and p["outcome"] == "failure" and p["type"] in
              ("java.lang.AssertionError", "org.junit.ComparisonFailure", "junit.framework.AssertionFailedError")
              and marker in p["message"] and p["method_on_stack"] and
              SHARED_ASSERTION.get(id_, name.rsplit(".", 1)[-1]) in p["test_frame"] and
              p["test_frame"].endswith(ASSERTION_LINE.get(id_, ""))):
            verdict = "red-to-green"
        else:
            verdict = "unmatched-parent"
        rows.append({"id": id_, "method": name, "verdict": verdict, "parent": p, "candidate": c})
    return rows, unexpected


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", default=WITNESS, help="pinned commit or ref (default: original PR head)")
    parser.add_argument("--out", required=True, type=Path, help="new directory for JSON, XML, Gradle logs")
    parser.add_argument("--gradle", type=Path, help="optional executable Gradle wrapper, e.g. for offline CI")
    args = parser.parse_args()
    args.out = args.out.resolve()
    args.out.mkdir(parents=True, exist_ok=False)
    if args.gradle:
        args.gradle = args.gradle.resolve(strict=True)
    ref = git("rev-parse", "--verify", "--end-of-options", f"{args.candidate}^{{commit}}").decode().strip()
    for fixed in (PARENT, WITNESS):
        git("cat-file", "-e", f"{fixed}^{{commit}}")
    files, cases = sources(), read_cases()
    digests = {str(path): hashlib.sha256(blob).hexdigest() for path, blob in files.items()}
    with tempfile.TemporaryDirectory(prefix="rivet-jit-parent-") as temp:
        pcode, p = run_leg(PARENT, Path(temp), args.out / "parent", args.gradle, files, cases)
    with tempfile.TemporaryDirectory(prefix="rivet-jit-candidate-") as temp:
        ccode, c = run_leg(ref, Path(temp), args.out / "candidate", args.gradle, files, cases)
    results, unexpected = evaluate(cases, p, c)
    counts = {k: sum(r["verdict"] == k for r in results) for k in
              ("red-to-green", "control", "unmatched-parent", "candidate-not-green")}
    valid = (pcode == 1 and ccode == 0 and not unexpected and
             counts["red-to-green"] > 0 and not counts["unmatched-parent"] and not counts["candidate-not-green"])
    refs = {"parent": PARENT, "candidate": ref, "original_pr": WITNESS}
    report = {"parent": PARENT, "candidate": ref, "fixture_revision": WITNESS,
              "git_trees": {k: git("rev-parse", f"{v}^{{tree}}").decode().strip() for k, v in refs.items()},
              "projected_source_sha256": {k: projection(v, digests) for k, v in refs.items()},
              "harness_sha256": digests, "gradle_exit": {"parent": pcode, "candidate": ccode},
              "counts": counts, "unexpected_tests": unexpected, "verified": valid, "cases": results}
    (args.out / "results.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(counts), "verified:", valid)
    return 0 if valid else 1


if __name__ == "__main__":
    sys.exit(main())

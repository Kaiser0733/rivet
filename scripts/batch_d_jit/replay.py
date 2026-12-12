"""Replay the Batch D alarm, chess and transport probes against two clean, pinned source trees."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
LEDGER = json.loads((HERE / "ledger.json").read_text())
TESTS = "app/src/test/java/com/kaiser/rivet/"
PREFIX = "com.kaiser.rivet."
SCRIPTS = {"scripts/test_runtime_manifest.py", "scripts/test_redesign_navigation.py", "scripts/test_improvements.py"}
TIMELINE = "test_improvements.ImprovementsTest.test_compaction_process_and_saved_notice_both_reach_the_timeline"
HEADER = "test_redesign_navigation.RedesignNavigationTest.test_home_header_and_composer_are_the_only_main_entry_points"


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def prepare(folder, ref):
    subprocess.run(["tar", "-xf", "-", "-C", folder], input=git("archive", ref), check=True)
    for path, digest in LEDGER["probes"].items():
        check((path.startswith(TESTS) or path in SCRIPTS) and ".." not in Path(path).parts, "Unexpected source " + path)
        data = git("show", "HEAD:" + path)
        check(hashlib.sha256(data).hexdigest() == digest, "Changed probe " + path)
        dest = folder / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)


def source_checks(folder, label):
    case = "test_runtime_manifest.AlarmManifestJiTTest"
    run = subprocess.run([sys.executable, "-B", "-m", "unittest", "-v", case, TIMELINE, HEADER], cwd=folder / "scripts",
                         text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    output = run.stdout
    for line in output.splitlines():
        if line.startswith(("FAIL:", "ERROR:", "Ran ", "OK", "FAILED", "AssertionError:")):
            print(line[:190])
    parent = label == "parent"
    check(run.returncode == int(parent), "Unexpected manifest test exit")
    check("Ran 6 tests" in output and "skipped" not in output, "Missing manifest controls")
    if parent:
        check("FAILED (failures=4)" in output, "Expected four Python parent assertions")
        for name in (TIMELINE, HEADER):
            check("FAIL: " + name.split(".")[-1] in output, "Unexpected source shape failure")
        check("AssertionError: 0 != 1" in output and "rivet.alarm.ALARM_CONTEXT" in output,
              "Unexpected header or transcript mismatch")
        for variant in ("debug", "release"):
            check("FAIL: test_the_paired_alarm_components_pass_in_" + variant in output, "Wrong manifest assertion")
        check(output.count("AssertionError: unexpected") == 2 and
              output.count("permissions: ['android.permission.RECEIVE_BOOT_COMPLETED']") == 2,
              "Wrong parent rejection")
    else:
        check(output.strip().endswith("OK"), "Manifest tests did not pass")


def verify(folder, expected, failures, status):
    seen = set()
    for xml in (folder / "app/build/test-results/testDebugUnitTest").glob("TEST-*.xml"):
        for case in ET.parse(xml).iter("testcase"):
            name = case.get("classname").removeprefix(PREFIX) + "#" + case.get("name")
            check(name in expected and name not in seen, "Unexpected or duplicate " + name)
            seen.add(name)
            check(case.find("skipped") is None and case.find("error") is None, "Error or skip " + name)
            failure = case.find("failure")
            if name not in failures:
                check(failure is None, "Unexpected failure " + name)
                continue
            check(failure is not None, "Missing assertion failure " + name)
            check(failure.get("type") in {"java.lang.AssertionError", "org.junit.ComparisonFailure"},
                  "Not an assertion " + name)
            check(failures[name] in (failure.text or ""), "Wrong assertion site " + name)
    check(expected == seen, "Missing methods: " + str(sorted(expected - seen)))
    check(status == (1 if failures else 0), "Unexpected Gradle exit: " + str(status))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inputs-only", action="store_true")
    parser.add_argument("--python-only", action="store_true")
    args = parser.parse_args()
    parent = LEDGER["base"]
    check(git("rev-parse", parent + "^{tree}").decode().strip() == LEDGER["baseTree"], "Changed parent")
    for path, digest in LEDGER["candidateTrees"].items():
        check(git("rev-parse", "HEAD:" + path).decode().strip() == digest, "Changed candidate " + path)
    reds = dict(LEDGER["parentAssertions"])
    methods = set(reds) | set(LEDGER["controls"])
    check(len(methods) == len(reds) + len(LEDGER["controls"]), "Duplicate control")
    selectors = [item for name in sorted(methods) for item in ("--tests", PREFIX + name.replace("#", "."))]
    for label, ref in (("parent", parent), ("candidate", "HEAD")):
        with tempfile.TemporaryDirectory(prefix="rivet-d-") as tmp:
            folder = Path(tmp)
            prepare(folder, ref)
            if args.inputs_only:
                print(label, len(methods), "app methods + 6 Python methods staged, not run")
                continue
            source_checks(folder, label)
            if args.python_only:
                continue
            cmd = [os.environ.get("RIVET_GRADLE", "./gradlew"), "--offline", "--no-daemon", "--max-workers=1",
                   "-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4",
                   "-Pkotlin.compiler.execution.strategy=in-process"]
            if os.environ.get("RIVET_INIT_SCRIPT"):
                cmd.extend(["-I", str(Path(os.environ["RIVET_INIT_SCRIPT"]).resolve())])
            run = subprocess.run(cmd + [":app:testDebugUnitTest", *selectors], cwd=folder)
            failures = reds if label == "parent" else {}
            verify(folder, methods, failures, run.returncode)
            print(label, len(methods) - len(failures), "passed,", len(failures), "expected assertion failures")


if __name__ == "__main__":
    main()

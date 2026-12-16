"""Replay only the Batch C overlay against two clean, pinned source trees."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
LEDGER = json.loads((HERE / "ledger.json").read_text())
TESTS = "app/src/test/java/com/kaiser/rivet/"
PREFIX = "com.kaiser.rivet."


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def prepare(folder, ref, jni):
    subprocess.run(["tar", "-xf", "-", "-C", folder], input=git("archive", ref), check=True)
    for path, digest in LEDGER["probes"].items():
        check(path.startswith(TESTS) and ".." not in Path(path).parts, "Unexpected source " + path)
        data = git("show", "HEAD:" + path)
        check(hashlib.sha256(data).hexdigest() == digest, "Changed probe " + path)
        dest = folder / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
    if not jni:
        return []
    probe = (HERE / "LongForeground.kt").read_bytes()
    check(hashlib.sha256(probe).hexdigest() == LEDGER["jni"]["sha256"], "Changed JNI probe")
    (folder / TESTS / "runtime/LongForeground.kt").write_bytes(probe)
    native = folder / "terminal-emulator/src/main/jni"
    source = (native / "command.c").read_text().replace('"/system/bin/sh"', '"/bin/sh"')
    (folder / "host-command.c").write_text(source)
    include = Path(os.environ["JAVA_HOME"]) / "include"
    subprocess.run(["cc", "-shared", "-fPIC", "-Wall", "-Wextra", "-Werror",
                    "-I", include, "-I", include / "linux", "-I", native, folder / "host-command.c",
                    "-o", folder / "libtermux.so"], check=True)
    init = folder / "host.init.gradle"
    init.write_text("allprojects { tasks.withType(Test).configureEach { " +
                    "systemProperty 'java.library.path', rootProject.projectDir.absolutePath } }\n")
    return ["-I", str(init)]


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
    parser.add_argument("--jni", action="store_true", help="Linux/JDK only. Adds a real 2-minute wait per side.")
    args = parser.parse_args()
    parent = LEDGER["base"]
    check(git("rev-parse", parent + "^{tree}").decode().strip() == LEDGER["baseTree"], "Changed parent")
    for path, digest in LEDGER["candidateTrees"].items():
        check(git("rev-parse", "HEAD:" + path).decode().strip() == digest, "Changed candidate " + path)
    reds = dict(LEDGER["parentAssertions"])
    if args.jni:
        reds.update(LEDGER["jni"]["parentAssertions"])
    methods = set(reds) | set(LEDGER["controls"])
    check(len(methods) == len(reds) + len(LEDGER["controls"]), "Duplicate control")
    selectors = [item for name in sorted(methods) for item in ("--tests", PREFIX + name.replace("#", "."))]
    for label, ref in (("parent", parent), ("candidate", "HEAD")):
        with tempfile.TemporaryDirectory(prefix="rivet-c-") as tmp:
            folder = Path(tmp)
            opts = prepare(folder, ref, args.jni)
            if args.inputs_only:
                print(label, len(methods), "methods staged, not run")
                continue
            cmd = [os.environ.get("RIVET_GRADLE", "./gradlew"), "--offline", "--no-daemon", "--max-workers=1",
                   "-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4",
                   "-Pkotlin.compiler.execution.strategy=in-process"]
            if os.environ.get("RIVET_INIT_SCRIPT"):
                cmd.extend(["-I", str(Path(os.environ["RIVET_INIT_SCRIPT"]).resolve())])
            run = subprocess.run(cmd + opts + [":app:testDebugUnitTest", *selectors], cwd=folder)
            failures = reds if label == "parent" else {}
            verify(folder, methods, failures, run.returncode)
            print(label, len(methods) - len(failures), "passed,", len(failures), "expected assertion failures")


if __name__ == "__main__":
    main()

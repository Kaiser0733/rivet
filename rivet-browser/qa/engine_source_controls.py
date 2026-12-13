#!/usr/bin/env python3
"""Run parent and candidate checks on a disposable copy of the pinned source subset."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import engine_intake as gate

PLATFORM = "2507cf762abe2171a8cb3c289837fc71f2e66e598f396f1cc10bb7dc10020329"
API = "736c6044f2bd19b829f5938274bcf6be573ddcaa3bd8701088cab09b3464052f"
GV = "org.mozilla.geckoview."
JS_TEST = r"""
const fs = require("fs");
const vm = require("vm");
const src = fs.readFileSync(process.argv[1], "utf8");
const stop = src.indexOf("  get rootLogger()");
const start = src.indexOf("  _silentLogging(aScope)");
const methods = src.slice(start < 0 ? src.indexOf("  initLogging(aTag, aScope)") : start, stop);
const token = "fixture-canary";
let emitted = 0;
function sink(...args) { if (args.includes(token)) emitted++; }
const instance = {debug: sink, warn: sink};
const utils = vm.runInNewContext("({" + methods + "})", {
  AppConstants: {platform:"android"},
  ChromeUtils: {defineLazyGetter(o, k, f) {o[k] = f();}},
  Log: {repository: {getLogger() { return {}; }}},
  console: {createInstance() { return instance; }}
});
utils._log = (_, level, strings, values) => sink(...values);
for (const name of ["initLogging", "initLoggingConsole"]) {
  const scope = {};
  if (utils[name]("Synthetic", scope) !== scope) throw Error();
  scope.debug(["address: ", ""], token);
  scope.warn(["address: ", ""], token);
  scope.debug.uri = token;
}
process.stdout.write(String(emitted));
"""


def classpath(cache, out):
    pins = (gate.BASE.parent.parent / "qualified/runtime.sha256").read_text().splitlines()
    approved = {s.split()[1]: s.split()[0] for s in pins}
    gate.must(len(approved) == len(pins) == 51, "inventory-count")
    jars = []
    found = set()
    for artifact in sorted(cache.glob("*/*/*/*/*")):
        if artifact.name not in approved or gate.sha(artifact) != approved[artifact.name]:
            continue
        if artifact.name in found:
            continue
        found.add(artifact.name)
        if artifact.suffix == ".jar":
            jars.append(artifact)
        elif artifact.suffix == ".aar":
            with ZipFile(artifact) as aar:
                if "classes.jar" in aar.namelist():
                    local = out / (artifact.name + ".jar")
                    local.write_bytes(aar.read("classes.jar"))
                    jars.append(local)
    gate.must(found == set(approved), "dependency-pin")
    return jars


def controls(tree, cp, out, changed):
    gate.tree(tree, changed)
    paths = [tree / p for p in [*gate.files(), gate.SESSION]]
    for p in paths:
        if p.suffix == ".mjs":
            subprocess.run(["node", "--check", p], check=True)
    utils = next(p for p in paths if p.name == "GeckoViewUtils.sys.mjs")
    count = subprocess.check_output(["node", "-e", JS_TEST, utils])
    gate.must(count == (b"0" if changed else b"6"), "js-control")
    java = [p for p in paths if p.suffix == ".java"]
    subprocess.run(["javac", "-J-Xmx400m", "-proc:none", "-implicit:none", "-Xlint:none",
                    "--release", "17", "-encoding", "UTF-8", "-cp", cp, "-d", out, *java], check=True)
    for slot, callback in ((4, b".onLocationChange:"), (7, b".onSlowScript:"), (8, b".onPageStart:")):
        handler = GV + "GeckoSession$" + str(slot)
        code = subprocess.check_output(["javap", "-p", "-c", "-cp", out, handler])
        gate.must(code.count(callback) == 1 and code.count(b"android/util/Log.d:") == int(not changed),
                  "java-control")
    for cls, marker in [("ContentInputStream", b"Cannot open the uri:"), ("PromptController", b"Invalid prompt:")]:
        code = (out / "org/mozilla/geckoview" / (cls + ".class")).read_bytes()
        gate.must((marker in code) != changed, "payload-control")
    prefs = (tree / "mobile/android/app/geckoview-prefs.js").read_text()
    if changed:
        gate.prefs(prefs)
    else:
        gate.must('pref("devtools.console.stdout.chrome", true);' in prefs, "parent-console")
    label = "candidate" if changed else "parent"
    print(f"{label}: 15 source hashes, {len(java)} Java, 4 JS, callbacks=3/3, "
          f"known_logs={0 if changed else 3}, payload_constants={0 if changed else 2}, "
          f"mock_JS_emissions={count.decode()}/6, privacy_pass=no")


def main():
    parser = argparse.ArgumentParser()
    for name in ("source", "platform", "api", "dependency-cache"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    gate.must(gate.sha(args.platform) == PLATFORM and gate.sha(args.api) == API, "classpath-pin")
    gate.tree(args.source, False)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        tree = root / "source"
        for path in [*gate.files(), gate.SESSION]:
            (tree / path).parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(args.source / path, tree / path)
        cp = os.pathsep.join(map(str, [args.platform, args.api, *classpath(args.dependency_cache, root)]))
        controls(tree, cp, root / "parent", False)
        for patch in (gate.BASE / "redact-android-uri-logs.patch", gate.PATCH):
            subprocess.run(["git", "apply", "--check", patch], cwd=tree, check=True)
            subprocess.run(["git", "apply", patch], cwd=tree, check=True)
        controls(tree, cp, root / "candidate", True)


if __name__ == "__main__":
    main()

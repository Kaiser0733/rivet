#!/usr/bin/env python3
"""Private library-only reproduction and read-only admission. Never a shipping gate."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import textwrap
from zipfile import ZipFile

BASE = Path(__file__).resolve().parent.parent / "third_party/geckoview"
PATCH = BASE / "quiet-frontend.patch"
MANIFEST = BASE / "quiet-frontend.json"
WORKFLOW = "855469a13638d2f502dd880a58a7cb219af1d7a0fa9fa7c9e350bfb35d6344a9"
SOURCE = "28eab01ab96ba4885f9f693a946bf027b7d15658"
ORIGINAL = "9b61fb4b0c3f4d9bf533515a7e0892fc0a70ee9944396c0b8326cf729c413cb0"
CHANGED = "281df449cb8cdeaf60a3f08b6814ad49049ad5be6c5eb32395196b65eb16823d"
SESSION = "mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoSession.java"
NATIVE = "2e030ec0ac5ef2f273956206106941d08e7cfc83bf590f509280e164ec3d7fa0"
QUIET = "109f5c7f9fa0541cccdcc058e74b5268a4890b6c8ff913005d49442cf83e50f7"
INDEX = "56b200e2e860c7bf9b760a194545058a9231174556e9fdda975f84b073e36774"
REJECTED = {
    "32fb6839c777c1204691535f4a69c99a194bf79029fa38a31811c9ecf5acab45",  # 3-line proof only
    "fb5e59afe697c42499addd2aa43842b15d1d12104539e124d8c4aeff93ea22d1",  # stock ARM64
    "5ce783e36c790be586759716aa1813050b786710875a880bc2d3e0af4a18ee91",  # stock all
}
PREFS = {
    "consoleservice.logcat": "false",
    "devtools.console.stdout.chrome": "false",
    "geckoview.console.enabled": "false",
    "geckoview.logging": '"Fatal"',
    "security.webauth.webauthn": "false",
    "security.webauthn.enable_conditional_mediation": "false",
}


def must(ok, name):
    if not ok:
        raise ValueError(name)


def sha(p):
    with p.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def files():
    must(sha(PATCH) == QUIET and sha(MANIFEST) == INDEX, "patch-pin")
    return json.loads(MANIFEST.read_bytes())


def tree(root, changed):
    expected = files()
    expected[SESSION] = {"before": ORIGINAL, "after": CHANGED}
    for name, pins in expected.items():
        must(sha(root / name) == pins["after" if changed else "before"], "source-pin")


def unique(z):
    must(len(z.namelist()) == len(set(z.namelist())), "duplicate-entry")


def prefs(data):
    for name, value in PREFS.items():
        matches = re.findall(r'(?m)^\s*pref\("' + re.escape(name) + r'",\s*([^;]+)\);', data)
        must(matches == [value], "pref-pin")


def omni(archive):
    unique(archive)
    for name, pins in files().items():
        if name.endswith(".mjs"):
            raw = archive.read("modules/" + Path(name).name)
            must(hashlib.sha256(raw).hexdigest() == pins["after"], "module-pin")
    found = [name for name in archive.namelist() if name.endswith("/geckoview-prefs.js")]
    must(len(found) == 1 and found[0] in {
        "defaults/pref/geckoview-prefs.js", "defaults/pref/arm64-v8a/geckoview-prefs.js"
    }, "pref-layout")
    prefs(archive.read(found[0]).decode())


def packed(aar):
    with ZipFile(aar) as archive:
        unique(archive)
        libs = {}
        for name in archive.namelist():
            if name.endswith(".so"):
                must(re.fullmatch(r"jni/arm64-v8a/[^/]+\.so", name), "abi")
                with archive.open(name) as handle:
                    libs[Path(name).name] = hashlib.file_digest(handle, "sha256").hexdigest()
        proof = "".join(f"{name}:{libs[name]}\n" for name in sorted(libs)).encode()
        must(len(libs) == 15 and hashlib.sha256(proof).hexdigest() == NATIVE, "native-pin")
        with ZipFile(io.BytesIO(archive.read("assets/omni.ja"))) as modules:
            omni(modules)
        with ZipFile(io.BytesIO(archive.read("classes.jar"))) as jar:
            unique(jar)
            markers = {"GeckoSession$4": b"onLocationChange", "GeckoSession$7": b"onSlowScript",
                       "GeckoSession$8": b"onPageStart"}
            for name, callback in markers.items():
                code = jar.read("org/mozilla/geckoview/" + name + ".class")
                must(callback in code and b" uri=" not in code, "callback")
            forbidden = {
                "geckoview/ContentInputStream": (b"Cannot open the uri:", b"The uri is", b"Cannot read the uri:"),
                "geckoview/PromptController": (b"Invalid prompt:", b"Invalid prompt, invalid data"),
                "gecko/media/GeckoHLSResourceWrapper": (b"created with url =",),
                "gecko/media/GeckoHlsPlayer": (b"Uri is ",),
                "geckoview/TranslationsController": (b"site uri origin:",),
            }
            for name, markers in forbidden.items():
                code = jar.read("org/mozilla/" + name + ".class")
                must(not any(key in code for key in markers), "java-log-constant")


def receipt(digest):
    return {"schema": "rivet.gv.local-rebuild.v1", "sha256": digest, "source": SOURCE,
            "workflow": WORKFLOW, "frontend": QUIET, "native": NATIVE, "privacy_pass": False}


def verify(aar, digest):
    must(aar.is_absolute() and not aar.is_symlink() and aar.is_file(), "file")
    must(re.fullmatch("[0-9a-f]{64}", digest) and digest not in REJECTED, "rejected-or-invalid-pin")
    must(aar.name == "candidate.aar" and sha(aar) == digest, "artifact-pin")
    must(aar.with_name("build.json").read_text() == json.dumps(receipt(digest), sort_keys=True) + "\n",
         "build-receipt")
    packed(aar)


def recipe(workflow, output=None):
    # Only the hash-checked, successful job body. Do not execute a YAML file or
    # accept arbitrary scripts. Its existing network, disk and task guards remain.
    must(hashlib.sha256(workflow).hexdigest() == WORKFLOW, "recipe-pin")
    body = textwrap.dedent(workflow.decode().split("<<'PY'\n", 1)[1].rsplit("\n          PY", 1)[0])
    if output is not None:
        manifest = files()
        hook = '    require(sha(src / SOURCE) == CHANGED, "changed_checkout_mismatch")'
        done = '    witness(rebuilt, False)'
        must(body.count(hook) == body.count(done) == 1, "recipe-layout")
        patch = f"""
    manifest = {manifest!r}
    patch = Path({str(PATCH)!r})
    require(sha(patch) == {QUIET!r}, "frontend_pin")
    for path, pins in manifest.items():
        require(sha(src / path) == pins["before"], "preimage")
    run(["git", "apply", "--check", patch], src)
    run(["git", "apply", patch], src)
    for path, pins in manifest.items():
        require(sha(src / path) == pins["after"], "postimage")
"""
        body = body.replace(hook, hook + patch)
        body = body.replace(done, done + "\n    shutil.copyfile(aar, Path(" + repr(str(output)) + "))")
    compile(body, "<pinned-library-job>", "exec")
    return body


def rebuild(args):
    # Baseline leaves no binary. The private mode writes only to a new local
    # directory; neither mode invokes a client APK task or an upload.
    args.temp = args.temp.resolve(strict=True)
    args.sdk = args.sdk.resolve(strict=True)
    args.jdk = args.jdk.resolve(strict=True)
    raw = args.workflow.read_bytes()
    out = None
    if args.private_dir:
        out = args.private_dir.absolute() / "unreviewed.tmp"
    body = recipe(raw, out)
    must(shutil.disk_usage(args.temp).free >= 16 * 1024**3, "builder-headroom")
    if out:
        out.parent.mkdir(mode=0o700, parents=False, exist_ok=False)
    os.umask(0o077)
    subprocess.run(["/usr/bin/python3", "-I", "-u", "-", args.temp, args.sdk, args.jdk],
                   input=body.encode(), env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}, check=True)
    if out:
        must(not out.is_symlink() and out.is_file(), "no-library")
        digest = sha(out)
        must(digest not in REJECTED, "not-candidate")
        packed(out)
        out.with_name("build.json").write_text(json.dumps(receipt(digest), sort_keys=True) + "\n")
        out.rename(out.with_name("candidate.aar"))
        print(f"LOCAL_REVIEW_ONLY sha256={digest} privacy_pass=no")


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="action", required=True)
    run = commands.add_parser("replay")
    for name in ("workflow", "temp", "sdk", "jdk"):
        run.add_argument("--" + name, type=Path, required=True)
    run.add_argument("--private-dir", type=Path, help="NEW owner-only directory for extra frontend build")
    check = commands.add_parser("verify")
    check.add_argument("--aar", type=Path, required=True)
    check.add_argument("--sha256", required=True)
    args = parser.parse_args()
    try:
        if args.action == "replay":
            rebuild(args)
        else:
            verify(args.aar, args.sha256)
            print("INTAKE_CHECKS=pass privacy_pass=no")
    except Exception as e:
        print("HOLD reason=" + (str(e) if type(e) is ValueError and re.fullmatch("[a-z-]+", str(e)) else type(e).__name__))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent
BASE = "online.vastraalabs.rivet.probe.p2"
# name, source project, installed package, key, pinned key (server only).
APKS = [
    ("server", "server", "server", "trusted", "trusted"),
    ("server-mispinned", "server", "server", "trusted", "wrong"),
    ("client", "client", "client", "trusted", None),
    ("client-wrong", "client", "client", "wrong", None),
    ("client-debug", "client", "client", "debug", None),
    ("other", "client", "other", "other", None),
    ("other-same-signer", "client", "other", "trusted", None),
]


def run(*cmd, **kwargs):
    return subprocess.run([str(x) for x in cmd], check=True, **kwargs)


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def make_keys(work, env):
    keys = {}
    for key in ("trusted", "wrong", "debug", "other"):
        debug = key == "debug"
        alias = "androiddebugkey" if debug else "fixture"
        subject = "CN=Android Debug,O=Android,C=US" if debug else "CN=P2 " + key
        path = work / (key + ".p12")
        base = ["-keystore", path, "-alias", alias, "-storepass:env", "P2_PASSWORD"]
        run("keytool", "-genkeypair", *base, "-keyalg", "RSA", "-keysize", "2048",
            "-storetype", "PKCS12", "-validity", "30", "-dname", subject, env=env)
        cert = run("keytool", "-exportcert", *base, env=env, stdout=subprocess.PIPE).stdout
        keys[key] = (path, alias, hashlib.sha256(cert).hexdigest())
    if len({v[2] for v in keys.values()}) != len(keys):
        raise RuntimeError("fixture keys must be distinct")
    return keys


def compile_dex(bt, android, work, project, pin):
    generated = work / "generated"
    generated.mkdir()
    aidl = ROOT / "contract"
    run(bt / "aidl", "-I" + str(aidl), "-o" + str(generated), *aidl.rglob("*.aidl"))
    if pin:
        data = ", ".join("(byte)0x" + pin[i:i+2] for i in range(0, len(pin), 2))
        (generated / "Pin.java").write_text(
            f"package {BASE}.server; final class Pin {{ static final byte[] CERT = {{{data}}}; }}")
    classes = work / "classes"
    classes.mkdir()
    javac = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
    run(*javac, "-source", "8", "-target", "8", "-Xlint:-options", "-bootclasspath", android,
        "-d", classes, *generated.rglob("*.java"), *(ROOT / project).glob("*.java"))
    dex = work / "dex"
    dex.mkdir()
    run(bt / "d8", "--debug", "--min-api", "28", "--lib", android,
        "--output", dex, *sorted(classes.rglob("*.class")))
    return dex / "classes.dex"


def build(sdk, out, tmp):
    bt = sdk / "build-tools/35.0.0"
    android = sdk / "platforms/android-35/android.jar"
    if not android.is_file() or not (bt / "aidl").is_file():
        raise ValueError("Install platforms;android-35 and build-tools;35.0.0 under ANDROID_HOME.")
    env = dict(os.environ, P2_PASSWORD=secrets.token_urlsafe(24))
    keys = make_keys(tmp, env)
    dexes = {}
    artifacts = {}
    for name, project, package, key, pin in APKS:
        work = tmp / name
        work.mkdir()
        cache = (project, pin)
        if cache not in dexes:
            dexes[cache] = compile_dex(bt, android, work, project, pin and keys[pin][2])
        manifest = (ROOT / project / "AndroidManifest.xml").read_text().replace(
            "PACKAGE_ID", BASE + "." + package).replace("DEBUGGABLE", str(key == "debug").lower())
        (work / "AndroidManifest.xml").write_text(manifest)
        unsigned, aligned = work / "unsigned.apk", work / "aligned.apk"
        run(bt / "aapt2", "link", "-I", android, "--manifest", work / "AndroidManifest.xml",
            "--min-sdk-version", "28", "--target-sdk-version", "35", "--version-code", "1",
            "-o", unsigned)
        with zipfile.ZipFile(unsigned, "a") as z:
            z.write(dexes[cache], "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
        run(bt / "zipalign", "4", unsigned, aligned)
        final = out / (name + ".apk")
        path, alias, cert = keys[key]
        run(bt / "apksigner", "sign", "--ks", path, "--ks-key-alias", alias,
            "--ks-pass", "env:P2_PASSWORD", "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "false", "--v4-signing-enabled", "false", "--out", final,
            aligned, env=env)
        verify = run(bt / "apksigner", "verify", "--verbose", "--print-certs", final,
                     text=True, stdout=subprocess.PIPE).stdout
        if re.findall(r"certificate SHA-256 digest: ([0-9a-f]+)", verify) != [cert]:
            raise ValueError("APK signer mismatch: " + name)
        if "Verified using v2 scheme (APK Signature Scheme v2): true" not in verify:
            raise ValueError("APK v2 signature missing: " + name)
        artifacts[name] = {"package": BASE + "." + package, "sha256": digest(final),
                           "cert_sha256": cert, "bytes": final.stat().st_size}
    (out / "artifacts.json").write_text(json.dumps(artifacts, indent=2) + "\n")
    print(f"Built and verified {len(artifacts)} diagnostic APK variants in {out}")


def main():
    parser = argparse.ArgumentParser(description="Build the P2 fixture with new, disposable signing keys.")
    parser.add_argument("--out", type=Path, required=True, help="New or empty output folder")
    args = parser.parse_args()
    sdk = os.environ.get("ANDROID_HOME")
    if not sdk:
        parser.error("Set ANDROID_HOME to the Android SDK.")
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if any(out.iterdir()):
        parser.error("Output folder must be empty; each run creates fresh keys.")
    with tempfile.TemporaryDirectory(prefix="rivet-p2-keys-") as work:
        build(Path(sdk).resolve(), out, Path(work))


if __name__ == "__main__":
    main()

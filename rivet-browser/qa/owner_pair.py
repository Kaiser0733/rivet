"""Verify package metadata for the owner-only ARM64 checkpoint. No installation."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

MAIN = "com.kaiser.rivet"
BROWSER = MAIN + ".browser"
BUILD45 = "66aaa92386680077b30474209252aff21af5c64ac03b6c3a85da91e88c168981"
CERT = "5a945192c086e9412e36d3af3f5c270198d581982b0a7b6e9b67cff3bc7fa80b"
NATIVES = "2e030ec0ac5ef2f273956206106941d08e7cfc83bf590f509280e164ec3d7fa0"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_tool(path, *args):
    proc = subprocess.run([path, *args], capture_output=True, timeout=120)
    require(proc.returncode == 0, "verification tool failed")
    return proc.stdout.decode("utf-8")


def identity(package, info, xml, signing):
    app = package == MAIN
    rows = re.findall(r"^package: name='([^']+)' versionCode='(\d+)'", info, re.M)
    require(len(rows) == 1 and rows[0][0] == package, "package or code")
    require(not re.search(r"\bsplit=|:sharedUserId\(|:versionCodeMajor\(", xml), "package shape")
    require("application-debuggable" not in info and
            not re.search(r":(?:debuggable|testOnly)\([^)]*\)=(?!false\b)", xml), "build type")
    require(re.search(r":allowBackup\([^)]*\)=false\b", xml), "backup")
    require(re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})$",
                       signing, re.M) == [CERT], "signer")
    require(re.findall(r"^Number of signers: (\d+)$", signing, re.M) == ["1"], "signer count")
    for v in (2, 3):
        require(re.search(fr"^Verified using v{v} scheme [^\n]+: true$", signing, re.M), "signature")
    floor = 26 if app else 28
    require(re.findall(r"^(?:minSdkVersion|sdkVersion):'(\d+)'", info, re.M)
            == [str(floor)], "SDK floor")
    require(re.findall(r"^targetSdkVersion:'(\d+)'", info, re.M) == ["35"], "target SDK")
    abis = re.findall(r"^native-code: (.*)$", info, re.M)
    require(len(abis) == 1 and "'arm64-v8a'" in abis[0].split(), "ARM64")
    expected = MAIN + ".MainActivity" if app else BROWSER + ".companion.BrowserActivity"
    require(re.findall(r"^launchable-activity: name='([^']+)'", info, re.M) == [expected], "launcher")
    if app:
        trial = re.escape(MAIN + ".ALARM_TRIAL")
        flag = fr':name\([^)]*\)="{trial}"[^\n]*\n\s*A: [^\n]*:value\([^)]*\)=true\b'
        require(len(re.findall(flag, xml)) == 1, "alarm trial")
    else:
        require(re.search(r"^application: label='Rivet Browser' icon='[^']+'", info, re.M),
                "browser label or icon")
        require(abis[0].split() == ["'arm64-v8a'"], "browser ABI")
        require(re.search(r":usesCleartextTraffic\([^)]*\)=false\b", xml), "cleartext")
    return int(rows[0][1])


def inspect(tools, apk, package):
    signing = read_tool(tools / "apksigner", "verify", "--verbose", "--print-certs", apk)
    info = read_tool(tools / "aapt2", "dump", "badging", apk)
    xml = read_tool(tools / "aapt2", "dump", "xmltree", apk, "--file", "AndroidManifest.xml")
    return identity(package, info, xml, signing)


def advance(candidate, installed, floor):
    require(floor <= installed < candidate <= 2_100_000_000, "version must advance")


def engine_parts(path, folder):
    with ZipFile(path) as zip_file:
        names = zip_file.namelist()
        require(len(names) == len(set(names)), "duplicate member")
        hashes = {}
        for entry in zip_file.infolist():
            if not entry.filename.endswith(".so"):
                continue
            parent, _, name = entry.filename.rpartition("/")
            require(parent == folder + "/arm64-v8a" and name not in hashes, "unexpected ABI")
            with zip_file.open(entry) as stream:
                hashes[name] = hashlib.file_digest(stream, "sha256").hexdigest()
        proof = "".join(f"{name}:{hashes[name]}\n" for name in sorted(hashes))
        require(len(hashes) == 15 and hashlib.sha256(proof.encode()).hexdigest() == NATIVES,
                "unexpected Gecko native set")
        require(zip_file.getinfo("assets/omni.ja").file_size > 0, "empty Gecko archive")
        with zip_file.open("assets/omni.ja") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest()


def no_engine(path):
    with ZipFile(path) as apk:
        for name in apk.namelist():
            require(not name.endswith(("/libxul.so", "/libmozglue.so", "/omni.ja")),
                    "Gecko asset in Rivet")
            if re.fullmatch(r"classes\d*\.dex", name):
                require(b"Lorg/mozilla/geckoview/" not in apk.read(name), "Gecko class in Rivet")


def verify(args):
    if args.mode == "baseline":
        require(digest(args.prior) == BUILD45 and args.prior.stat().st_size == 35_824_919,
                "wrong baseline")
        require(inspect(args.tools, args.prior, MAIN) == 45, "wrong code")
        no_engine(args.prior)
        return dict(scope="Build 45 metadata only", signer_sha256=CERT, alarm_trial=True)
    paths = dict(main=args.main, browser=args.browser, engine=args.engine)
    pins = {role: getattr(args, role + "_sha256") for role in paths}
    for role, path in paths.items():
        require(digest(path) == pins[role], "artifact mismatch")
    main = inspect(args.tools, args.main, MAIN)
    browser = inspect(args.tools, args.browser, BROWSER)
    advance(main, args.installed_main, 45)
    advance(browser, args.installed_browser, 0)
    no_engine(args.main)
    require(engine_parts(args.engine, "jni") == engine_parts(args.browser, "lib"),
            "Gecko archive mismatch")
    for role, path in paths.items():
        require(digest(path) == pins[role], "changed during verification")
    return dict(scope="static metadata only", main_code=main, browser_code=browser,
                native_files=15, signer_sha256=CERT, sha256=pins,
                apk_bytes={role: paths[role].stat().st_size for role in ("main", "browser")})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tools", type=Path, required=True)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("baseline").add_argument("prior", type=Path)
    pair = modes.add_parser("pair")
    for role in ("main", "browser", "engine"):
        pair.add_argument("--" + role, type=Path, required=True)
        pair.add_argument("--" + role + "-sha256", required=True)
    pair.add_argument("--installed-main", type=int, required=True)
    pair.add_argument("--installed-browser", type=int, required=True,
                      help="0 only for a verified first install")
    try:
        result = verify(parser.parse_args())
    except (OSError, ValueError, KeyError, RuntimeError, BadZipFile, subprocess.SubprocessError):
        print("HOLD: package, signature, archive, version or tool check failed.", file=sys.stderr)
        return 2
    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())

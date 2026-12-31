"""Offline E0 checks only. No invocation approves a browser for real content."""

import argparse
import hashlib
from pathlib import Path
import sys
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
APP = "com.kaiser.rivet.browser"
PERMISSION = APP + ".permission.BRIDGE"
ANDROID = "{http://schemas.android.com/apk/res/android}"
DOMAINS = {
    "root", "file", "database", "sharedpref", "external",
    "device_root", "device_file", "device_database", "device_sharedpref",
}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def android(**attributes):
    return {ANDROID + key: value for key, value in attributes.items()}


def verify_manifest(manifest, variant):
    require(manifest.tag == "manifest" and manifest.attrib == {"package": APP},
            "unexpected companion identity")
    require(sorted(child.tag for child in manifest) ==
            ["application", "permission", "queries", "uses-sdk"],
            "unexpected manifest surface or permission")
    sdk = manifest.find("uses-sdk")
    require(sdk.attrib == android(minSdkVersion="28", targetSdkVersion="35"),
            "unexpected platform range")
    permission = manifest.find("permission")
    require(permission.attrib == android(name=PERMISSION, protectionLevel="signature"),
            "signature permission changed")
    queries = manifest.find("queries")
    require(len(queries) == 1 and queries[0].tag == "package"
            and queries[0].attrib == android(name="com.kaiser.rivet"), "broad package query")

    app = manifest.find("application")
    policy = android(
        allowBackup="false", dataExtractionRules="@xml/data_extraction_rules",
        fullBackupContent="@xml/backup_rules", label="@string/app_name",
        networkSecurityConfig="@xml/network_security_config", usesCleartextTraffic="false",
        extractNativeLibs="false",
    )
    if variant == "debug":
        policy.update(android(debuggable="true"))
    require(app.attrib == policy, "unexpected app policy")
    require(len(app) == 1 and app[0].tag == "service" and len(app[0]) == 0,
            "unexpected app component or intent filter")
    require(app[0].attrib == android(
        name=APP + ".companion.ipc.BrowserBridgeService",
        enabled="@bool/browser_bridge_enabled", exported="true", permission=PERMISSION,
    ), "unexpected bridge declaration")


def verify_resources(res):
    artwork = {
        "mipmap-anydpi-v26/browser_launcher.xml": "c706d913f11cfed7d8d722ecbe65de17284467c2f94d31416f444cad6f0449e5",
        "mipmap-anydpi-v26/browser_launcher_round.xml": "c706d913f11cfed7d8d722ecbe65de17284467c2f94d31416f444cad6f0449e5",
        "drawable/browser_badge.xml": "e0076618e70d7da938621387ac1b7dc6127db7c2f5d1f82b032c88db0c6cb45a",
        "drawable/browser_background.xml": "3630ecffe05fc305f6fc40c517f4a0974a27af668f07a138aa1bfcc423d765fa",
        "drawable-nodpi-v4/browser_monochrome.png": "475d39b833f3b22e2ce83c16be4f4a4c2923a77271c0988f6d289fcc1f61e05f",
        "drawable-nodpi-v4/browser_portrait.png": "18ed1d5f68fb635edc657b42bd656aac7ce3ce2b8700311eac65b63209682a17",
        "drawable-nodpi-v4/browser_launcher_foreground.png": "5f44e2bd8f94e38891cdc8bfb09dad536f6cd1778a7c5b6860fd1ec821b5bea4",
        "mipmap-mdpi-v4/browser_launcher.png": "c2edb55fe57b8a1ae111dcd5aa76c593b1330e4efb3b6f342ee747ccedc6a34f",
        "mipmap-hdpi-v4/browser_launcher.png": "60e79ea3394e4ef6fd26c655b4522d71758686b56574ed16f2cda8d5ed58b875",
        "mipmap-xhdpi-v4/browser_launcher.png": "4e1ade8b3adfd2c54b9071b1293d538fb75bd32c136c794063a7afac8e04edcf",
        "mipmap-xxhdpi-v4/browser_launcher.png": "67402aedeaa476fe4db7bc326633ea2acdb679703ac7c84b3c58cc290bc7f971",
        "mipmap-xxxhdpi-v4/browser_launcher.png": "217b4b429260c59c9e2556b50e7c687ab32bfcd189e587480169c21097e38c0c",
        "mipmap-mdpi-v4/browser_launcher_round.png": "e7cb6346af793dfa0cccdde0091c1a367fd56d93bc638568b9a100b130bca7eb",
        "mipmap-hdpi-v4/browser_launcher_round.png": "75b5bd922e01fd08dc29260b62a1f2ad7d3cd5f1bcac2d23b13e0570a7a766e7",
        "mipmap-xhdpi-v4/browser_launcher_round.png": "26aadc8b19535632ac5b78c795b3ea58bda760c2430d55e1a2d10ccdcb92720e",
        "mipmap-xxhdpi-v4/browser_launcher_round.png": "3bfcc533cf8d8780db32d8cb2d716be162101270ba1c23b08d330b8856c802ce",
        "mipmap-xxxhdpi-v4/browser_launcher_round.png": "7d914f78e74cff5730fa96b5ff38f51735c4715f43f64b7208da79fa48fd8321",
    }
    expected = {*artwork, "values/values.xml", "xml/backup_rules.xml",
                "xml/data_extraction_rules.xml", "xml/network_security_config.xml"}
    require({f.relative_to(res).as_posix() for f in res.rglob("*") if f.is_file()} == expected,
            "unreviewed resources or overrides")
    for name, digest in artwork.items():
        require(not (res / name).is_symlink(), "artwork redirect")
        pinned(res / name, digest)
    values = ET.parse(res / "values/values.xml").getroot()
    bridge = [it for it in values if it.get("name") == "browser_bridge_enabled"]
    require(len(bridge) == 1 and bridge[0].tag == "bool" and bridge[0].text == "false",
            "bridge not disabled")

    xml = res / "xml"
    net = ET.parse(xml / "network_security_config.xml").getroot()
    require(net.tag == "network-security-config" and len(net) == 1
            and net[0].tag == "base-config" and net[0].get("cleartextTrafficPermitted") == "false"
            and len(net[0]) == 1 and net[0][0].tag == "trust-anchors"
            and len(net[0][0]) == 1 and net[0][0][0].tag == "certificates"
            and net[0][0][0].attrib == {"src": "system"}, "network policy changed")

    backup = ET.parse(xml / "backup_rules.xml").getroot()
    transfer = ET.parse(xml / "data_extraction_rules.xml").getroot()
    require(backup.tag == "full-backup-content" and transfer.tag == "data-extraction-rules"
            and [it.tag for it in transfer] ==
            ["cloud-backup", "device-transfer", "cross-platform-transfer"]
            and transfer[2].get("platform") == "ios", "backup or transfer mode absent")
    for section in (backup, *transfer):
        excluded = {it.get("domain") for it in section
                    if it.tag == "exclude" and it.get("path") == "."}
        require(excluded == DOMAINS and len(section) == len(DOMAINS),
                "incomplete backup or transfer exclusion")


def verify_inert(intermediates):
    for variant in ("debug", "release"):
        name = variant.capitalize()
        folder = intermediates / "merged_manifest" / variant / f"process{name}MainManifest"
        verify_manifest(ET.parse(folder / "AndroidManifest.xml").getroot(), variant)
        verify_resources(intermediates / "packaged_res" / variant / f"package{name}Resources")


def pinned(path, sha):
    with path.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == sha,
                "unknown artifact; re-audit required")


def check_p6(args):
    pinned(args.aar, "5ce783e36c790be586759716aa1813050b786710875a880bc2d3e0af4a18ee91")
    pinned(args.sources, "ce4747655ea84c2d32fec47c2b35a2b61692a91ab6489a9a83b640bd6004c91f")
    pinned(args.original, "dfb827f1e7e6b7b9ab9748ec103cef1ee2554987ddc6c45c25df6e923ec08ea3")
    pinned(args.quick, "f146d0427106b011cf46510ee7bed3d4e01b289de773c25b8d8071c42972ae61")
    pinned(ROOT / "third_party/geckoview/redact-android-uri-logs.patch",
           "899f8742f72cdbc4de2467f5b71623289e88ab4594944da88fa6c543096a0afc")
    with ZipFile(args.sources) as sources:
        lines = sources.read("org/mozilla/geckoview/GeckoSession.java").splitlines()
    call = b'Log.d(LOGTAG, "handleMessage " + event + " uri=" + message.getString("uri"));'
    sites = [index for index, line in enumerate(lines, 1) if line.strip() == call]
    require(sites == [733, 1012, 1059], "source witness changed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    inert = modes.add_parser("inert", help="check AGP merged manifests and packaged resources")
    inert.add_argument("--intermediates", type=Path, default=ROOT / "app/build/intermediates")
    p6 = modes.add_parser("p6", help="re-identify the rejected historical pair of probes")
    for artifact in ("aar", "sources", "original", "quick"):
        p6.add_argument(artifact, type=Path)
    args = parser.parse_args()
    try:
        if args.mode == "p6":
            check_p6(args)
            print("HOLD: P6 stock engine has three unsafe URI log sites. No real pages.")
            return 1
        verify_inert(args.intermediates)
    except (OSError, ET.ParseError, BadZipFile, KeyError):
        print("HOLD: required evidence missing or unreadable.", file=sys.stderr)
        return 2
    except ValueError as error:
        print(f"HOLD: {error}.", file=sys.stderr)
        return 2
    print("INERT ONLY: both manifest and resource policies match. No engine approved.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

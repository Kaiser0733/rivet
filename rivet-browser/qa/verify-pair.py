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
        "drawable/browser_background.xml": "01d99c08ce45753fdd64be9c535be78684c7d96b71e31e8ed5b0162105b7a48b",
        "drawable-nodpi-v4/browser_notification.png": "3fcf1286df7b85b9626e95649629a3f8a6f413a8b04e8008ab46ac6ae9071603",
        "drawable-nodpi-v4/browser_logo.png": "60933dd161dc4f26c24ed92538522f2bb6fed7aed90e72f31189e21c94c89b2d",
        "drawable-nodpi-v4/browser_launcher_foreground.png": "fbf8f75b363d861127f08580dbe5a03bee635031a74702fa4d06548e5edfb424",
        "mipmap-mdpi-v4/browser_launcher.png": "92418ebb521606ed77cb9507b507a7b2a14fcd46c5194863d3245383c4070b8c",
        "mipmap-mdpi-v4/browser_launcher_round.png": "600a6c8c707d9aebb1ae22a622c2d649ab4dfd2ad5e8b9effe0eca32f045e092",
        "mipmap-hdpi-v4/browser_launcher.png": "97358ff7c8c8825f77292d93d5d91a8c0b8b5891c22517c82c072569a54823ca",
        "mipmap-hdpi-v4/browser_launcher_round.png": "64559be51c749ea4c06e1b7c5a7a22d1664f03756c0c5b2b86d0da2ca5474a4b",
        "mipmap-xhdpi-v4/browser_launcher.png": "9189a69c8fb362ffdd59e06bd4c469bf01643b14485ef5ccce3f352619b35687",
        "mipmap-xhdpi-v4/browser_launcher_round.png": "5d9197659b762d48a67816c56aa3a9aa09efee6cf7c89db53c1219db6e1c8cbd",
        "mipmap-xxhdpi-v4/browser_launcher.png": "f2bf988b1ed2d5cddfa7d500168f422fcf9ec3a8a81fba4f9e2313fd2fe465d1",
        "mipmap-xxhdpi-v4/browser_launcher_round.png": "d416482f729ca6038838b5496d77b519ca18a780e983736feb449f0c0fe3d512",
        "mipmap-xxxhdpi-v4/browser_launcher.png": "fae933c08c27a8833ae56bbcb5b1cb34a9ff687230aa1ad1048aaa0fe8f7050e",
        "mipmap-xxxhdpi-v4/browser_launcher_round.png": "f9fe41403d07720c46edc3d30faa9aa1e122b43fb8eee6f8364fadbb0de3ccc6",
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

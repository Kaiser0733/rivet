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
        "mipmap-anydpi-v26/browser_launcher.xml": "ac42ccd23ef4d6ba5f4b25cf5eecfa2c5caafccdc7757001e18038e20758d715",
        "mipmap-anydpi-v26/browser_launcher_round.xml": "ac42ccd23ef4d6ba5f4b25cf5eecfa2c5caafccdc7757001e18038e20758d715",
        "drawable/browser_badge.xml": "e0076618e70d7da938621387ac1b7dc6127db7c2f5d1f82b032c88db0c6cb45a",
        "drawable/browser_background.xml": "3630ecffe05fc305f6fc40c517f4a0974a27af668f07a138aa1bfcc423d765fa",
        "drawable-nodpi-v4/browser_monochrome.png": "475d39b833f3b22e2ce83c16be4f4a4c2923a77271c0988f6d289fcc1f61e05f",
        "drawable-nodpi-v4/browser_portrait.png": "18ed1d5f68fb635edc657b42bd656aac7ce3ce2b8700311eac65b63209682a17",
        "drawable-nodpi-v4/browser_launcher_foreground.png": "5ad9532e8d8b6457b807820bb8941159e8e4776bd14aec5427423400471ac3b2",
        "mipmap-mdpi/browser_launcher.png": "5314349dd625bf9a1cea6821c4bcb85476b3236f15c2ce8635e1a39d42a14d8b",
        "mipmap-hdpi/browser_launcher.png": "41fdd5e9fe48fdcf9a097b1fa86b8f63e9760a8f075a3351c83afaa0c236022b",
        "mipmap-xhdpi/browser_launcher.png": "b73a2063ee13d70474d28eba52d70172589285b9b746a8c35c57eaaa93f58e39",
        "mipmap-xxhdpi/browser_launcher.png": "2187db4273fcf7821212614f45df1be4a911624b06acb343816aa5b87d8f8e03",
        "mipmap-xxxhdpi/browser_launcher.png": "39f8ec15b9a318f93b1a1b1ad573bc91b014c5d74a4621ab1262f9fe8e0ad990",
        "mipmap-mdpi/browser_launcher_round.png": "cb1391a9981b448d7a06ad017a7b2a0b3d6ae59ffce94d8fc33199896436c1a5",
        "mipmap-hdpi/browser_launcher_round.png": "88036c561e598880853bb63018e56be3f265fa15b2112267b00e1b7afdfa11cd",
        "mipmap-xhdpi/browser_launcher_round.png": "e86e7ebdaa5932a6c416082d6ceca6c4751e08a067f16d8bcdc0af2079d1c2e2",
        "mipmap-xxhdpi/browser_launcher_round.png": "24cd5e2e920e96f08baba628a986e4f861dd67becd1514ea0d7691ef5100e44b",
        "mipmap-xxxhdpi/browser_launcher_round.png": "d2af07ca0a1def707aca0340f0ba39248eb63292eb3a6162b571d9cf907e0bcc",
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

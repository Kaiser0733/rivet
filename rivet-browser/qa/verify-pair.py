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
        "drawable/browser_badge.xml": "dcf92d8c6158e811df9540823540e9221011e76c5a429b27fcbba735a50aca81",
        "drawable/browser_frame.xml": "8c7d9284d8495518078b4decbb8e8f3a0f0e7a2db3ea4aa49f67ba09f715f0d1",
        "drawable/browser_background.xml": "daecfa14b07d81614a6306c109e203f1a97fade38600085ee2228e4c4e544f2b",
        "drawable/browser_monochrome.xml": "4d78c75b7eb9bd1a1aa01d031ba8f0c1b18c2193cbfd8c000c7a75407f4a2e2e",
        "drawable-nodpi-v4/browser_portrait.png": "90fb09035073ae08b295477f415b41b81d6cf25541219977a2cc45253f32c972",
        "drawable-nodpi-v4/browser_launcher_foreground.png": "c5fe7d529d597631bad3bd82bc46deb1e4b6ac426ad278dd102768f4f7eab1c3",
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

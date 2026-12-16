"""Check both generated manifests, without packaging or signing an APK."""
import argparse
from pathlib import Path
import sys
from xml.etree import ElementTree

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from runtime_manifest import ANDROID, verify_release_runtime_manifest


def check(source, trial):
    verify_release_runtime_manifest(source)
    manifest = ElementTree.fromstring(source)
    assert manifest.get("package") == "com.kaiser.rivet", "unexpected package"
    flags = [item for item in manifest.findall("application/meta-data")
             if item.get(ANDROID + "name") == "com.kaiser.rivet.ALARM_TRIAL"]
    assert len(flags) == 1, "missing or duplicated private alarm trial flag"
    value = flags[0].get(ANDROID + "value")
    assert value == ("true" if trial else "false"), "unexpected private alarm trial flag: " + str(value)
    assert flags[0].get(ANDROID + "resource") is None, "trial must be a literal boolean"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--trial", action="store_true", help="Expect the private test flag, not a normal build.")
    parser.add_argument("--build", type=Path, default=Path("app/build"))
    args = parser.parse_args()
    for variant in ("debug", "release"):
        root = args.build / "intermediates/merged_manifest" / variant
        matches = list(root.glob("process*MainManifest/AndroidManifest.xml"))
        assert len(matches) == 1, "Run :app:process" + variant.capitalize() + "MainManifest first"
        check(matches[0].read_text(), args.trial)
        print(variant, "merged manifest verified; local alarm trial:", "on" if args.trial else "off")


if __name__ == "__main__":
    main()

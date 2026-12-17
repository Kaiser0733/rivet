"""Read-only owner-pair check for stale build labels. Does not build or sign."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
from zipfile import BadZipFile, ZipFile


RIVET = "com.kaiser.rivet"
BROWSER = RIVET + ".browser"
LABEL = re.compile(r"\bH\s+test\b|\btest_build_id\b", re.IGNORECASE)
BADGING = re.compile(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'")


def check_sources(root):
    if (root / "docs/qa/h-test-label.py").exists():
        raise ValueError("Stale label overlay present.")
    for prefix in ("app/src", "rivet-browser/app/src"):
        sources = root / prefix
        if not sources.is_dir():
            raise ValueError(f"Missing app sources: {prefix}")
        for path in sources.rglob("*"):
            if not path.is_file() or path.suffix not in (".kt", ".java", ".xml"):
                continue
            if path.name == "build_id.xml" or LABEL.search(path.read_text(encoding="utf-8")):
                raise ValueError(f"Stale build label in {path.relative_to(root)}")


def check_artifact(aapt2, apk, expected):
    receipt = subprocess.check_output(
        [aapt2, "dump", "badging", apk], text=True, stderr=subprocess.DEVNULL, timeout=30,
    )
    rows = [BADGING.match(line) for line in receipt.splitlines() if line.startswith("package:")]
    if len(rows) != 1 or not rows[0] or rows[0].groups() != expected:
        raise ValueError(f"{expected[0]} does not match its pinned plain version.")
    check_packed_labels(apk, expected[0])


def check_packed_labels(apk, package):
    with ZipFile(apk) as archive:
        if "resources.arsc" not in archive.namelist():
            raise ValueError(f"Missing resources for {package}.")
        for name in archive.namelist():
            if name != "resources.arsc" and not re.fullmatch(r"classes\d*\.dex", name):
                continue
            data = archive.read(name)
            for encoding in ("utf-8", "utf-16-le"):
                if any(marker.encode(encoding) in data for marker in ("H test", "test_build_id")):
                    raise ValueError(f"Stale build label in {package} {name}.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="mode", required=True)
    source = commands.add_parser("source")
    source.add_argument("root", type=Path)
    pair = commands.add_parser("pair")
    pair.add_argument("--aapt2", type=Path, required=True)
    pair.add_argument("--code", required=True)
    pair.add_argument("--version", required=True)
    pair.add_argument("rivet", type=Path)
    pair.add_argument("browser", type=Path)
    args = parser.parse_args()
    try:
        if args.mode == "source":
            check_sources(args.root)
        else:
            if not args.code.isdecimal() or not re.fullmatch(r"\d+\.\d+\.\d+", args.version):
                raise ValueError("Supply the pinned plain version and version code.")
            for apk, package in ((args.rivet, RIVET), (args.browser, BROWSER)):
                check_artifact(args.aapt2, apk, (package, args.code, args.version))
    except (OSError, ValueError, BadZipFile, subprocess.SubprocessError) as error:
        print(f"HOLD: plain version check failed. {error}", file=sys.stderr)
        return 2
    print("Plain app labels verified.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Package firefox-extension/ into a deterministic .xpi for the kit ZIP."""
import argparse
import json
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "firefox-extension"


def package(output: Path) -> Path:
    output.parent.mkdir(parents=True, exist_ok=True)
    fixed = (1980, 1, 1, 0, 0, 0)
    files = sorted(path for path in SOURCE.rglob("*") if path.is_file())
    if not files:
        raise SystemExit("firefox-extension is empty")
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for path in files:
            name = path.relative_to(SOURCE).as_posix()
            info = zipfile.ZipInfo(name, fixed)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, path.read_bytes())
    return output


def main() -> None:
    parser = argparse.ArgumentParser()
    version = json.loads((SOURCE / "manifest.json").read_text())["version"]
    parser.add_argument("output", nargs="?", default=str(ROOT / f"rivet-firefox-relay-{version}.xpi"))
    args = parser.parse_args()
    print(package(Path(args.output)))


if __name__ == "__main__":
    main()

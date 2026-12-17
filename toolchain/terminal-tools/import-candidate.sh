#!/usr/bin/env bash
# Import reviewed toolchain artifacts, not an APK. Do not execute target files.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
source_dir="$(realpath "${1:?usage: import-candidate.sh <verified artifact directory>}")"
destination="$root/toolchain/src/main/jniLibs/arm64-v8a"
notices="$root/toolchain/src/main/assets/terminal-tool-notices"
[[ ! -e "$notices" ]] || { echo "Review and remove the older notice set before import"; exit 2; }

# Actions ZIP transit does not preserve executable mode consistently. Copy only
# named regular binaries into fresh temp storage; check bytes and exact ELF shape.
verify_dir="$(mktemp -d)"
trap 'rm -rf "$verify_dir"' EXIT
mkdir "$verify_dir/native"
mapfile -t binaries < <(python3 -c \
    'import sys; sys.path.insert(0, sys.argv[1]); from verify import BINARIES; print("\n".join(BINARIES.values()))' "$here")
for f in "${binaries[@]}"; do
    [[ -f "$source_dir/native/$f" && ! -L "$source_dir/native/$f" ]]
    [[ ! -e "$destination/$f" && ! -L "$destination/$f" ]]
    install -m 755 "$source_dir/native/$f" "$verify_dir/native/$f"
done
python3 "$here/verify.py" "$verify_dir/native" --report "$verify_dir" --baseline "$destination"
cmp "$verify_dir/SHA256SUMS" "$source_dir/SHA256SUMS"
cmp "$here/sources.tsv" "$source_dir/SOURCES.tsv"

# Do not follow links or interpret arbitrary file paths in an artifact manifest.
python3 - "$source_dir" <<'PY'
import hashlib
from pathlib import Path, PurePosixPath
import re
import sys
source = Path(sys.argv[1])
licenses = source / "licenses"
if not licenses.is_dir() or licenses.is_symlink():
    raise SystemExit("Missing license set")
listed = {}
for line in (source / "LICENSE-SHA256SUMS").read_text().splitlines():
    digest, rel = line.split("  ", 1)
    path = PurePosixPath(rel)
    if not re.fullmatch(r"[0-9a-f]{64}", digest) or not path.parts or path.parts[0] != "licenses":
        raise SystemExit("Invalid license manifest")
    if ".." in path.parts or rel in listed:
        raise SystemExit("Unsafe license manifest path")
    listed[rel] = digest
found = {}
for entry in licenses.rglob("*"):
    if entry.is_symlink():
        raise SystemExit("License set contains symlinks")
    if entry.is_file():
        found[entry.relative_to(source).as_posix()] = hashlib.sha256(entry.read_bytes()).hexdigest()
if not found or found != listed:
    raise SystemExit("License manifest/matching bytes required")
PY

mkdir "$notices"
cp -R "$source_dir/licenses" "$notices/"
cp "$source_dir/LICENSE-SHA256SUMS" "$source_dir/SOURCES.tsv" "$verify_dir/SIZES.tsv" "$notices/"
for f in "${binaries[@]}"; do
    install -m 755 "$verify_dir/native/$f" "$destination/$f"
done
printf 'Imported checked Android toolchain binaries and their notices, no APK.\n'

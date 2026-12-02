#!/usr/bin/env bash
set -euo pipefail

output=$(realpath -m "$1")
mkdir -p "$(dirname "$output")"
staging=$(mktemp -d "$(dirname "$output")/.rivet-sources.XXXXXX")
trap 'rm -rf "$staging"' EXIT

cd "$(dirname "$0")/.."
bundle="$staging/rivet-toolchain-source"
mkdir -p "$bundle/upstream"
cp --parents -R LICENSE THIRD_PARTY_NOTICES.md licenses/GPL-2.0.txt .github/workflows/toolchain.yml \
  toolchain/{source-archives.txt,fetch-source-archive.sh,busybox.config,busybox-recipe.md,python-recipe.md,python-patches} \
  toolchain/git/{build.sh,git-recipe.md,patches} "$bundle/"

while read -r archive _; do
  bash toolchain/fetch-source-archive.sh "$archive" "$bundle/upstream"
done < toolchain/source-archives.txt

tar -czf "$staging/source.tar.gz" -C "$staging" rivet-toolchain-source
mv "$staging/source.tar.gz" "$output"

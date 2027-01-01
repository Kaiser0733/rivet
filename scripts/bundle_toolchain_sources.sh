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
  toolchain/{source-archives.txt,fetch-source-archive.sh,busybox.config,busybox-recipe.md,python-recipe.md,python-packages.lock,python-patches} \
  toolchain/git/{build.sh,git-recipe.md,patches} "$bundle/"

# The optional CLI's upstream and dependency provenance accompany any imported
# binaries. The baseline GPL source archive remains the corresponding source
# set for BusyBox/git; no optional binary is assumed to be present.
if [[ -d toolchain/src/main/assets/terminal-tool-notices ]]; then
  cp --parents -R .github/workflows/toolchain-git.yml toolchain/terminal-tools \
    toolchain/src/main/assets/terminal-tool-notices "$bundle/"
fi

while read -r archive _; do
  bash toolchain/fetch-source-archive.sh "$archive" "$bundle/upstream"
done < toolchain/source-archives.txt

tar -czf "$staging/source.tar.gz" -C "$staging" rivet-toolchain-source
mv "$staging/source.tar.gz" "$output"

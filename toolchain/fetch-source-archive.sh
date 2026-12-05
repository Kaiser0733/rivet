#!/usr/bin/env bash
set -euo pipefail

directory=$(cd "$(dirname "$0")" && pwd)
archive=$1
destination=${2:-.}
url=$(awk -v archive="$archive" '$1 == archive {print $2; found = 1} END {exit !found}' \
  "$directory/source-archives.txt")
partial=$(mktemp "$destination/.source-archive.XXXXXX")
trap 'rm -f "$partial"' EXIT

curl -fsSL --retry 3 --connect-timeout 20 --max-time 180 -o "$partial" "$url"
tar -tf "$partial" >/dev/null
mv "$partial" "$destination/$archive"
sha256sum "$destination/$archive"

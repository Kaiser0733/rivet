#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
javac --release 11 -d "$out" src/main/java/online/vastraalabs/rivet/probe/p1/ProbeUrls.java tests/ProbeUrlsTest.java
java -cp "$out" online.vastraalabs.rivet.probe.p1.ProbeUrlsTest

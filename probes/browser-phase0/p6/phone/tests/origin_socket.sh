#!/bin/sh
set -eu
base=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
jdk=""
if [ -n "${JAVA_HOME:-}" ]; then jdk="$JAVA_HOME/bin/"; fi
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT HUP INT TERM
"${jdk}javac" --release 8 -Xlint:-options -encoding UTF-8 -d "$out" \
  "$base/client/src/main/java/online/vastraalabs/rivet/probe/p6/phone/client/FixtureOrigin.java" \
  "$base/tests/OriginSocketTest.java"
"${jdk}java" -cp "$out" online.vastraalabs.rivet.probe.p6.phone.client.OriginSocketTest

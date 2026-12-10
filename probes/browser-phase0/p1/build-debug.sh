#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:?Set ANDROID_HOME to the SDK with Android 37.2 and Build Tools 36.0.0.}"
gradle_bin="${GRADLE_96:-gradle}"
if ! "$gradle_bin" --version | grep -Fqx 'Gradle 9.6.0'; then
    echo 'Set GRADLE_96 to the Gradle 9.6.0 executable.' >&2
    exit 1
fi
"$gradle_bin" --console=plain "-PprobeAbi=${1:-arm64-v8a}" assembleDebug
apk=build/outputs/apk/debug/p1-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify "$apk"
python3 verify-apk.py "$apk"
printf 'Install this debug-key-signed test APK: %s/%s\n' "$PWD" "$apk"

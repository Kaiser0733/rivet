#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
ndk="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to NDK 27.2.12479018}"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
out="${OUT:-$here/../src/main/jniLibs/arm64-v8a/librivetfetch.so}"
"$cc" -Wall -Wextra -Werror -fPIE -pie -Os -fvisibility=hidden \
  -Wl,-z,max-page-size=16384 -Wl,--gc-sections -s -o "$out" "$here/launcher.c"
sha256sum "$out"

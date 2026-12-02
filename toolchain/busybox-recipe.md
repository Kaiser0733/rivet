# BusyBox 1.36.1 for Android

Build for arm64-v8a, API 26, with Android NDK r27c. Run from the repository root.

1. Fetch the source named in [`source-archives.txt`](source-archives.txt) with
   `bash toolchain/fetch-source-archive.sh busybox-1.36.1.tar.bz2`. Extract
   the archive into a build directory under `toolchain/out/`.
2. Copy `toolchain/busybox.config` to `.config` in the extracted tree. The
   config disables `nslookup` because Bionic has no separate `libresolv`.
3. Use the NDK's `aarch64-linux-android26-clang` and `clang++` wrappers as
   `aarch64-linux-android-gcc` and `aarch64-linux-android-g++`. Use LLVM's
   `ar`, `ranlib` and `strip` with the same prefix. The
   [toolchain workflow](../.github/workflows/toolchain.yml) shows the wrapper
   commands.
4. From the source tree, run `make -j"$(nproc)" CROSS_COMPILE=aarch64-linux-android-`.
5. Check with `file` that `busybox` is a dynamic arm64 executable. Check
   `llvm-readelf -lW busybox` for the Android interpreter and `0x4000` LOAD
   alignment. Copy the binary to `toolchain/src/main/jniLibs/arm64-v8a/libbusybox.so`.

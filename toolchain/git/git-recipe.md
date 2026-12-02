# Git 2.56.0 for Android

Build for arm64-v8a, API 26, on Linux with Android NDK r27c, Make, Perl, `patch`,
`curl` and the standard archive utilities. Set `ANDROID_NDK_HOME` to the NDK
and run this from the repository root.

```sh
WORKDIR="$PWD/toolchain/git/work" OUTDIR="$PWD/toolchain/git/out" \
  bash toolchain/git/build.sh
```

The script recreates its work directory. It fetches the pinned sources in
[`toolchain/source-archives.txt`](../source-archives.txt) and links OpenSSL
3.3.2, libcurl 8.23.0, expat 2.10.0 and PCRE2 10.49 statically into Git. Git
uses the NDK's zlib. The patches in `toolchain/git/patches/` adapt Git to
Bionic and configure libcurl to use Rivet's certificate bundle.

The script checks that `libgit.so` and `libgit-remote-https.so` are PIEs with
`0x4000` LOAD alignment and only the expected system libraries in `DT_NEEDED`.
It writes the results and their checksums to `toolchain/git/out/`. Copy both
binaries to `toolchain/src/main/jniLibs/arm64-v8a/`.

#!/usr/bin/env bash
# Cross-build Rivet's separately staged arm64 terminal CLI candidates. No APK.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d "${RUNNER_TEMP:-/tmp}/rivet-terminal-tools.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
OUT="$(realpath -m "${1:?usage: build.sh <new output directory>}")"
ARCHIVES="${SOURCE_ARCHIVE_DIR:-$WORK/archives}"
[[ ! -e "$OUT" ]] || { echo "Choose a new output directory"; exit 2; }
mkdir -p "$ARCHIVES" "$WORK/src" "$WORK/deps" "$OUT/native" "$OUT/licenses"
SRC="$WORK/src"
DEPS="$WORK/deps"
LLVM="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK r27c}/toolchains/llvm/prebuilt/linux-x86_64/bin"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
export PATH="$LLVM:$PATH"
export CC="$LLVM/aarch64-linux-android26-clang"
export CXX="$LLVM/aarch64-linux-android26-clang++"
export AR="$LLVM/llvm-ar" RANLIB="$LLVM/llvm-ranlib" STRIP="$LLVM/llvm-strip"
export CFLAGS="-O2 -fPIE -ffunction-sections -fdata-sections"
export LDFLAGS="-pie -Wl,-z,max-page-size=16384 -Wl,--gc-sections"
export LC_ALL=C
HOST=aarch64-linux-android
BUILD="$(cc -dumpmachine)"
JOBS="${JOBS:-$(nproc)}"
export GOTOOLCHAIN=local

while read -r archive sha url; do
    [[ -n "$archive" && "$archive" != "#" ]] || continue
    [[ "$archive" =~ ^[A-Za-z0-9._-]+$ && "$sha" =~ ^[0-9a-f]{64}$ && "$url" == https://* ]]
    if [[ ! -f "$ARCHIVES/$archive" ]]; then
        curl --fail --show-error --silent --location --proto '=https' --proto-redir '=https' \
            --retry 2 --max-time 240 -o "$ARCHIVES/$archive.partial" "$url"
        printf '%s  %s\n' "$sha" "$ARCHIVES/$archive.partial" | sha256sum --check
        mv "$ARCHIVES/$archive.partial" "$ARCHIVES/$archive"
    fi
    printf '%s  %s\n' "$sha" "$ARCHIVES/$archive" | sha256sum --check
    tar -xf "$ARCHIVES/$archive" -C "$SRC"
done < "$here/sources.tsv"
cp "$here/sources.tsv" "$OUT/SOURCES.tsv"

ship() {
    install -m 755 "$1" "$OUT/native/$2"
    "$STRIP" --strip-all "$OUT/native/$2"
}
notice() {
    local path="$1" name="$2" count=0
    mkdir -p "$OUT/licenses/$name"
    for text in "$path"/LICENSE* "$path"/LICENCE* "$path"/COPYING* "$path"/NOTICE*; do
        [[ -f "$text" ]] || continue
        cp "$text" "$OUT/licenses/$name/"
        count=$((count + 1))
    done
    [[ "$count" -gt 0 ]] || { echo "No license text in $name"; return 1; }
}

# Independent from Rivet's older static git process. Both curl and ssh link
# this audited OpenSSL build, not an Android-private libcrypto or a Termux DSO.
(
    cd "$SRC/openssl-3.6.5"
    unset CFLAGS LDFLAGS
    ./Configure android-arm64 -D__ANDROID_API__=26 -DNO_SYSLOG \
        no-shared no-tests no-apps no-docs no-legacy no-engine \
        -fPIC --prefix="$DEPS" --libdir=lib
    make -j"$JOBS" build_libs
    make install_dev
)
notice "$SRC/openssl-3.6.5" openssl

(
    cd "$SRC/cli-2.108.0"
    export GOOS=android GOARCH=arm64 CGO_ENABLED=1
    go mod download
    go mod verify
    cp go.mod go.sum "$OUT/"
    go list -mod=readonly -deps -json ./cmd/gh > "$WORK/gh-deps.json"
    go build -mod=readonly -trimpath -buildmode=pie \
        -ldflags "-s -w -linkmode=external -extldflags=-Wl,-z,max-page-size=16384 -X github.com/cli/cli/v2/internal/build.Version=2.108.0" \
        -o "$WORK/gh" ./cmd/gh
)
ship "$WORK/gh" librivet_gh.so
notice "$SRC/cli-2.108.0" gh
install -m 644 "$(go env GOROOT)/LICENSE" "$OUT/licenses/gh/GO-LICENSE"
python3 "$here/dependency-notices.py" go "$WORK/gh-deps.json" "$OUT/licenses/gh-modules"

(
    cd "$SRC/curl-8.24.0"
    export CPPFLAGS="-I$DEPS/include"
    export LDFLAGS="$LDFLAGS -L$DEPS/lib"
    ./configure --host="$HOST" --build="$BUILD" --disable-shared --enable-static \
        --with-openssl="$DEPS" --with-zlib --with-ca-path=/system/etc/security/cacerts \
        --with-ca-fallback --without-libpsl --without-libidn2 --without-brotli \
        --without-zstd --without-librtmp --without-nghttp2 --without-nghttp3 \
        --without-ngtcp2 --without-libssh2 --disable-ares --disable-ldap --disable-ldaps \
        --disable-file --disable-ftp --disable-dict --disable-gopher --disable-imap \
        --disable-ipfs --disable-mqtt --disable-pop3 --disable-rtsp --disable-smtp \
        --disable-telnet --disable-tftp --disable-websockets --disable-manual --disable-docs
    [[ "$(./curl-config --protocols | sort | paste -sd,)" == "HTTP,HTTPS" ]]
    make -j"$JOBS" -C lib
    make -j"$JOBS" -C src curl
    ship src/curl librivet_curl.so
)
notice "$SRC/curl-8.24.0" curl

(
    cd "$SRC/jq-1.8.2"
    ./configure --host="$HOST" --build="$BUILD" --disable-shared --enable-static \
        --with-oniguruma=builtin --disable-docs
    # The direct jq target skips generated sources and the recursive vendor build.
    make -j"$JOBS"
    ship jq librivet_jq.so
)
notice "$SRC/jq-1.8.2" jq
notice "$SRC/jq-1.8.2/vendor/oniguruma" oniguruma

(
    cd "$SRC/openssh-10.6p2"
    python3 - <<'PY'
from pathlib import Path
import re
p = Path("pathnames.h")
s, count = re.subn(r'(?m)^#define\s+_PATH_CP\s+.*$', '#define _PATH_CP "/system/bin/cp"', p.read_text())
assert count == 1
p.write_text(s)

p = Path("openbsd-compat/explicit_bzero.c")
s = p.read_text()
for old, new in (
    (
        "static void (* volatile ssh_bzero)(void *, size_t) = bzero;",
        "static void *(* volatile ssh_memset)(void *, int, size_t) = memset;",
    ),
    ("\tssh_bzero(p, n);", "\tssh_memset(p, 0, n);"),
):
    assert s.count(old) == 1
    s = s.replace(old, f"#ifdef __ANDROID__\n{new}\n#else\n{old}\n#endif")
p.write_text(s)

p = Path("openbsd-compat/getrrsetbyname.c")
s = p.read_text()
for old, new in (
    (
        "#ifndef HAVE__RES_EXTERN",
        "#if !defined(HAVE__RES_EXTERN) && !defined(__ANDROID__)",
    ),
    (
        "\tstruct __res_state *_resp = _THREAD_PRIVATE(_res, _res, &_res);",
        "#ifndef __ANDROID__\n\tstruct __res_state *_resp = _THREAD_PRIVATE(_res, _res, &_res);\n#endif",
    ),
    ("\t/* initialize resolver */", "#ifndef __ANDROID__\n\t/* initialize resolver */"),
    ("#endif /* RES_USE_DNSEC */", "#endif /* RES_USE_DNSEC */\n#endif"),
    (
        "\t/* parse result */",
        """#ifdef __ANDROID__
\t/* res_query may report a truncated packet's full length. */
\tif (length < HFIXEDSZ || (size_t)length > sizeof(answer) ||
\t    (answer[2] & 0x02) != 0) {
\t\tresult = ERRSET_FAIL;
\t\tgoto fail;
\t}
#endif

\t/* parse result */""",
    ),
    (
        "\tif (response->header.qdcount != 1) {",
        """#ifdef __ANDROID__
\tif (response->answer == NULL) {
\t\tresult = ERRSET_FAIL;
\t\tgoto fail;
\t}
#endif

\tif (response->header.qdcount != 1) {""",
    ),
    (
        "#ifdef HAVE_HEADER_AD",
        "/* Android's raw DNS answer does not establish DNSSEC trust. */\n"
        "#if defined(HAVE_HEADER_AD) && !defined(__ANDROID__)",
    ),
):
    assert s.count(old) == 1
    s = s.replace(old, new)
p.write_text(s)
PY
    "$CC" $CFLAGS -c "$here/ssh-home.c" -o "$WORK/ssh-home.o"
    # OpenSSH's fallback macro breaks bionic's sentinel attribute.
    export CPPFLAGS="-I$DEPS/include -DBROKEN_SETRESGID -DHAVE_ATTRIBUTE__SENTINEL__=1"
    export LDFLAGS="$LDFLAGS -L$DEPS/lib"
    # Bionic exposes bzero in its header, not as a linkable symbol.
    "$CC" $CPPFLAGS -O0 -fno-builtin-bzero -Werror=implicit-function-declaration -x c - -o "$WORK/bzero-probe" <<'CHECK'
#include <strings.h>
static unsigned char value = 1;
int main(void) {
    bzero(&value, sizeof(value));
    return value;
}
CHECK
    ./configure --host="$HOST" --build="$BUILD" --disable-strip \
        --prefix=/system --sysconfdir=/system/etc/ssh --with-default-path=/system/bin \
        --with-ssl-dir="$DEPS" --without-openssl-header-check --without-ssh1 \
        --without-kerberos5 --without-pam --without-libedit --without-ldns \
        --disable-etc-default-login --disable-lastlog --disable-libutil \
        --disable-pututline --disable-pututxline --disable-utmp --disable-utmpx \
        --disable-wtmp --disable-wtmpx ac_cv_func_endgrent=yes \
        ac_cv_func_fmt_scaled=no ac_cv_func_readpassphrase=no ac_cv_func_strnvis=no ac_cv_func_bzero=yes
    # SCP's execvp must find ssh in Rivet's relocated toolchain.
    make -j"$JOBS" ssh scp ssh-keygen SSH_PROGRAM=ssh \
        "LDFLAGS=-L. -Lopenbsd-compat/ $LDFLAGS -Wl,--wrap=getpwuid $WORK/ssh-home.o"
    ship ssh librivet_ssh.so
    ship scp librivet_scp.so
    ship ssh-keygen librivet_ssh_keygen.so
)
notice "$SRC/openssh-10.6p2" openssh

(
    cd "$SRC/ripgrep-16.0.0"
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC"
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
    export CC_aarch64_linux_android="$CC"
    export AR_aarch64_linux_android="$AR"
    cp Cargo.lock "$OUT/rg-Cargo.lock"
    cargo +1.96.0 fetch --locked
    cargo +1.96.0 build --release --locked --offline --target aarch64-linux-android --bin rg
    cargo +1.96.0 metadata --locked --offline --format-version 1 \
        --filter-platform aarch64-linux-android > "$WORK/rg-deps.json"
    ship target/aarch64-linux-android/release/rg librivet_rg.so
)
notice "$SRC/ripgrep-16.0.0" ripgrep
python3 "$here/dependency-notices.py" cargo "$WORK/rg-deps.json" "$OUT/licenses/rg-crates"

(
    cd "$SRC/zip30"
    # Portable Unix ZIP creation only. Extraction uses maintained libarchive.
    # Avoid native probe execution; this target needs neither Termux support nor bz2.
    make -f unix/Makefile -j"$JOBS" zip CC="$CC" LD="$CC" \
        "CFLAGS=$CFLAGS -I. -DUNIX -DNO_BZIP2" "LFLAGS1=$LDFLAGS"
    ship zip librivet_zip.so
)
notice "$SRC/zip30" infozip

(
    cd "$SRC/libarchive-3.8.11"
    # Autotools lacks the include path supplied by upstream's Android.mk.
    export CPPFLAGS="-I$PWD/contrib/android/include${CPPFLAGS:+ $CPPFLAGS}"
    ./configure --host="$HOST" --build="$BUILD" --disable-shared --enable-static \
        --enable-bsdtar --enable-bsdunzip --disable-bsdcpio --disable-bsdcat \
        --without-bz2lib --without-lz4 --without-lzma --without-zstd \
        --without-openssl --without-nettle --without-xml2 --without-expat \
        --disable-acl --disable-xattr
    make -j"$JOBS" bsdtar bsdunzip
    ship bsdtar librivet_tar.so
    ship bsdunzip librivet_unzip.so
)
notice "$SRC/libarchive-3.8.11" libarchive

python3 "$here/verify.py" "$OUT/native" --report "$OUT" \
    --baseline "$here/../src/main/jniLibs/arm64-v8a"
(
    cd "$OUT"
    find licenses -type f -print0 | sort -z | xargs -0 sha256sum > LICENSE-SHA256SUMS
)
printf 'Built toolchain candidates, not an APK: %s\n' "$OUT"

# CPython 3.12.3 for Android

Build for arm64-v8a, API 26, with Android NDK r27c and a host CPython 3.12.3.
Run from the repository root. Set `ANDROID_NDK_HOME` to the NDK and
`RIVET_TOOLCHAIN_HOME` to Rivet's app-private toolchain directory on the
Android target.

```sh
ROOT="$PWD"
NDK="$ANDROID_NDK_HOME"
LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
SYSROOT="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
DEPS="$ROOT/toolchain/out/python/deps"
BUILD_PYTHON="$(command -v python3.12)"
export PATH="$LLVM:$PATH"
mkdir -p "$DEPS/lib" "$DEPS/include"
```

Extract CPython 3.12.3, SQLite 3.46.1 (`sqlite-autoconf-3460100.tar.gz`),
libffi 3.4.6 and OpenSSL 3.3.2 under `toolchain/out/python/`. Run each
of the following dependency commands in its source tree. Use the NDK's zlib
and CPython's bundled expat.

## SQLite

```sh
aarch64-linux-android26-clang -O2 -fPIC -ffunction-sections -fdata-sections \
  -DSQLITE_ENABLE_FTS3 -DSQLITE_ENABLE_FTS3_PARENTHESIS -DSQLITE_ENABLE_FTS4 \
  -DSQLITE_ENABLE_FTS5 -DSQLITE_ENABLE_RTREE -DSQLITE_ENABLE_MATH_FUNCTIONS \
  -DSQLITE_THREADSAFE=1 -c sqlite3.c -o sqlite3.o
llvm-ar rcs "$DEPS/lib/libsqlite3.a" sqlite3.o
cp sqlite3.h sqlite3ext.h "$DEPS/include/"
```

## libffi

```sh
CC=aarch64-linux-android26-clang CXX=aarch64-linux-android26-clang++ \
AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip \
CFLAGS="-O3 -fPIC -ffunction-sections -fdata-sections" \
LDFLAGS="-Wl,-z,max-page-size=16384" \
./configure --host=aarch64-linux-android --build=x86_64-linux-gnu \
  --prefix="$DEPS" --enable-static --disable-shared \
  --disable-multi-os-directory --disable-docs \
  ac_cv_func_memfd_create=no
for f in fficonfig.h */fficonfig.h; do
  [ -f "$f" ] && echo "#define FFI_MMAP_EXEC_WRIT 1" >> "$f"
done
make -j"$(nproc)" && make install
```

## OpenSSL

```sh
export ANDROID_NDK_ROOT="$NDK"
./Configure android-arm64 -D__ANDROID_API__=26 -DNO_SYSLOG \
  no-shared no-tests no-apps no-docs no-legacy no-engine \
  -fPIC -ffunction-sections -fdata-sections -O3 \
  --prefix="$DEPS" --openssldir="$RIVET_TOOLCHAIN_HOME/etc/tls"
make -j"$(nproc)" build_libs
make install_dev
```

## CPython

From the CPython source tree, apply the repository's patches in filename order.
They set the Android SONAME, resolve native extensions from the app's native
library directory and adapt the affected POSIX calls to Bionic.

```sh
for patch in "$ROOT"/toolchain/python-patches/*.patch; do
  patch -p1 < "$patch"
done
export PATH="$LLVM:$PATH"
export PKG_CONFIG_LIBDIR="$DEPS/lib/pkgconfig"
export PKG_CONFIG_PATH="$DEPS/lib/pkgconfig"

CC=aarch64-linux-android26-clang \
CXX=aarch64-linux-android26-clang++ \
AR=llvm-ar \
RANLIB=llvm-ranlib \
STRIP=llvm-strip \
READELF=llvm-readelf \
CFLAGS="-O3 -fPIC" \
CPPFLAGS="-I$DEPS/include -I$SYSROOT/usr/include -I$SYSROOT/usr/include/aarch64-linux-android" \
LDFLAGS="-L$DEPS/lib -L$SYSROOT/usr/lib/aarch64-linux-android/26 -Wl,-z,max-page-size=16384 -Wl,-rpath,'\$\$ORIGIN' -Wl,--gc-sections -Wl,--exclude-libs,libcrypto.a:libssl.a:libsqlite3.a:libffi.a" \
./configure \
  --host=aarch64-linux-android \
  --build=x86_64-linux-gnu \
  --prefix="$RIVET_TOOLCHAIN_HOME/python" \
  --with-build-python="$BUILD_PYTHON" \
  --enable-shared \
  --with-system-ffi \
  --with-openssl="$DEPS" \
  --enable-loadable-sqlite-extensions \
  --without-ensurepip \
  ac_cv_file__dev_ptmx=yes \
  ac_cv_file__dev_ptc=no \
  ac_cv_func_wcsftime=no \
  ac_cv_func_ftime=no \
  ac_cv_func_faccessat=no \
  ac_cv_func_link=no \
  ac_cv_func_linkat=no \
  ac_cv_buggy_getaddrinfo=no \
  ac_cv_little_endian_double=yes \
  ac_cv_posix_semaphores_enabled=yes \
  ac_cv_func_sem_open=yes \
  ac_cv_func_sem_timedwait=yes \
  ac_cv_func_sem_getvalue=yes \
  ac_cv_func_sem_unlink=yes \
  ac_cv_func_shm_open=yes \
  ac_cv_func_shm_unlink=yes \
  ac_cv_working_tzset=yes \
  ac_cv_header_sys_xattr_h=no \
  ac_cv_func_fexecve=no \
  ac_cv_func_getlogin_r=no \
  ac_cv_func_getloadavg=no \
  ac_cv_func_sem_clockwait=no \
  ac_cv_func_preadv2=no \
  ac_cv_func_pwritev2=no \
  ac_cv_func_close_range=no \
  ac_cv_func_copy_file_range=no
make -j"$(nproc)"
make install DESTDIR="$ROOT/toolchain/out/python/install"
```

## Package the runtime

- Copy the PIE interpreter as `libpython3.so` and the shared library as
  `libpython3.12.so` to `toolchain/src/main/jniLibs/arm64-v8a/`.
- Copy each extension module from `lib-dynload` to the same native-library
  directory as `libpyext_<module>.so`. These filenames allow Android to
  extract them from the APK.
- Package the standard library under `lib/python3.12/` in
  `toolchain/src/main/assets/python-stdlib.zip`. Put `SYMLINKS.manifest` at
  the archive root. Each entry maps an extension path in the standard
  library to its library filename, for example
  `lib/python3.12/lib-dynload/_ssl.cpython-312.so libpyext__ssl.so`.
- Verify arm64 ELF headers and `0x4000` LOAD alignment with `llvm-readelf`.
  Confirm the interpreter uses `$ORIGIN` and extensions resolve their
  dependencies from `libpython3.12.so` and the Android system libraries.

Rivet installs the overlays in `src/main/assets/python-network/` into
`lib/python3.12/` after extraction, including on existing installs. The
`_ssl` and `unicodedata` entry points load their APK libraries alongside
the running interpreter, rather than depending on writable extension links.
They run on first import, not at Python startup. The bundled CPython IDNA
codec's ASCII and label-validation paths are unchanged; it imports its Unicode
3.2 tables in `nameprep`, only when the original algorithm needs them. Rivet holds open a
private FIFO per module for the life of each command (or interactive shell). Its single permit
byte lives in kernel memory, not on disk. Under a per-module lock, a child
takes the byte before loading and returns it only on success. A failed or
interrupted load blocks later children of that command even if the disk marker
cannot be written. A newly started command gets distinct permits; the app never
replays a command. Exiting or stopping it closes the owner handles. If a child cannot check the permit, it does not attempt the load.
Neither module is required for local arithmetic, and certificate checks
are unchanged.

## Preinstalled Python packages

`toolchain/src/main/assets/python-packages.zip` holds the pure-Python
packages from the pinned wheels in `toolchain/python-packages.lock` under
`lib/python3.12/site-packages/`. Rivet extracts it into the Python home once
per asset version and reads it at startup; packages are not downloaded on
the device. The lxml Python files come from the Chaquopy Android arm64 wheel
in the lock file.

The matching native libraries are placed in
`toolchain/src/main/jniLibs/arm64-v8a/`:

- `libxml2.so`, `libxslt.so`, `libexslt.so` from the pinned Chaquopy wheels;
- `libpyext_lxml_etree.so`, `libpyext_lxml_objectify.so`,
  `libpyext_lxml_sax.so`, `libpyext_lxml_html_diff.so`,
  `libpyext_lxml__elementpath.so`, `libpyext_lxml_builder.so` renamed from
  the lxml wheel's `.so` files and patched to `RUNPATH=$ORIGIN`.

`Toolchain.preparePythonPackages` extracts the asset and links each lxml
extension module from `site-packages/lxml/` to its native library in the
APK library directory, so Android can map executable code from the read-only
APK path.

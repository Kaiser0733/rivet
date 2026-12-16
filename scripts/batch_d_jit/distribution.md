# Distribution check • source tree only

**Hold signing and distribution.** This is a technical inventory of inherited inputs and open decisions, not a legal conclusion, a verified source bundle or an APK review. Batch D adds no dependency, native executable, game engine, downloaded piece set or Termux component. Its build-script change only sets a manifest boolean from an explicit opt-in property. It does not change version, signer, updater or publishing workflow.

Run `python3 -B scripts/batch_d_jit/source_preflight.py` at this revision on Linux with Git and readelf. Relative to the Batch C parent, only `app/build.gradle.kts` changed in the reviewed distribution inputs. All 74 tracked arm64 toolchain entries, app packaging inputs for native code, terminal module, notices and release/source procedures are inherited. Counts below are observations on repository bytes, not the contents of a future APK.

## 1. Resolve Git and TLS linkage first

The [Git build](../../toolchain/git/build.sh) prepares static TLS and curl libraries, configures curl and Git against this OpenSSL build and links the HTTPS helper. Both checked-in Android ELFs contain the strings for Git 2.56.0 and OpenSSL 3.3.2. Their dynamic dependencies list only libc, libdl and libz. Together this supports static inclusion rather than a call to a separately installed OpenSSL. A build log or link map for the exact binaries is still needed.

| File in `toolchain/src/main/jniLibs/arm64-v8a` | SHA-256 |
| --- | --- |
| libgit.so | f0e862db754bf0207d9791840e455d7ee22a8532f7163adff88aaf5a2f590905 |
| libgit-remote-https.so | 790752df033dea3c7fb6baece256057baea0c8289c4f5bf1bc70b06683f82fe0 |

[Git's pinned COPYING](https://github.com/git/git/blob/v2.56.0/COPYING) specifies GPL version 2. I did not find a general OpenSSL linking exception there. [OpenSSL 3.3.2](https://github.com/openssl/openssl/blob/openssl-3.3.2/LICENSE.txt) is Apache-2.0. The [ASF compatibility note](https://www.apache.org/licenses/GPL-compatibility) flags Apache-2.0 and GPLv2 compatibility. This is about the combination **inside the Git files**, not the GPL status of every program that invokes Git. Pairing those files with source alone does not resolve that question. Have a qualified reviewer verify applicable permissions, or replace/rebuild with a reviewed compatible arrangement. Recheck HTTPS verification, trust roots, authentication and mobile behavior after any change.

## 2. Establish binary-to-source correspondence

- Keep the exact [BusyBox](https://www.busybox.net/license.html) and Git inputs, licences and notices, modified files and dates, dependencies, complete configurations, patches, build/install scripts and tool versions available with each covered distribution. Match these to the binaries, not merely matching version strings. Record authenticated source digests and reproducible outputs or explain and resolve each difference. Check Git, the HTTPS helper and BusyBox individually.
- [Six archives](../../toolchain/source-archives.txt) are named, with URLs but no pinned digests. The [bundler](../bundle_toolchain_sources.sh) fetches them and copies selected scripts, configs and patch sets. The [unit tests](../test_toolchain_sources.py) exercise fixture archives. They do not authenticate or rebuild the actual binaries. Review original launchers and their notices separately; e.g. the C download launcher is not part of this recipe.
- The [release workflow](../../.github/workflows/release.yml) uploads a signed artifact before the source step; the latter is conditional on a release tag. A tagged draft may pair APK and source, but that does not establish equivalent access for standalone CI artifacts, private handset transfers or mirrors. Check each channel, who receives what and how corresponding source and licence texts are delivered. Do not treat a private tester as automatic clearance.

## 3. Check notices beyond Git

- [App packaging](../../app/build.gradle.kts) and [APK checks](../verify_apk.py) cover the root licence and third-party notices, not an automatic audit of every component. Review actual archived files, credits, full licence texts, patch attribution and any source or relinking obligations. Verify [the emulator attribution](../../THIRD_PARTY_NOTICES.md) against the [pinned upstream revision](https://github.com/termux/termux-app/tree/084d709fbf23ea83b5cb85fd3d795c775be06676), file by file. Invoking an installed Termux is different from redistributing code.
- The [bundled pip 24.0 vendor manifest](https://github.com/pypa/pip/blob/24.0/src/pip/_vendor/vendor.txt) lists 24 entries. The wheel in the stdlib zip (SHA-256 `ba0d021a166865d2265246961bec0152ff124de910c5cc39f1156ce3fa7c69dc`) has one filename matching licence/copying, pip's own. Headers also exist, including [chardet's LGPL header](https://github.com/pypa/pip/blob/24.0/src/pip/_vendor/chardet/__init__.py). Inventory the vendors individually. Review [certifi](https://github.com/certifi/python-certifi/blob/2023.07.22/LICENSE) and the separately shipped CA file under their applicable terms, including [MPL 2.0](https://www.mozilla.org/en-US/MPL/2.0/); the PEM digests differ. Check CPython patches, native modules, curl, expat, PCRE2 and all other bundled inputs independently.

## 4. Later artifact gate

Only after the owner resolves the above, verify the actual combined private test build: package `com.kaiser.rivet`, production-compatible signer, approved higher version code than installed (2.2.0 was 44), upgrade without lost data, verified hashes and size, compiled permissions, both receiving components and private local-trial metadata. For any ordinary distribution the trial flag must be off. Never uninstall, force a downgrade or discard a signing identity to get past a mismatch. None of these artifact checks is established by a passing host test.

# GeckoView provenance · E0 review only

**No engine is included or approved.** The two historical P6 ARM64 apps identify a rejected
engine, not a production dependency. Nothing in this checkout grants permission to load
a page, including a manual one.

## Reviewed input

[Mozilla Maven metadata](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/maven-metadata.xml)
reported `org.mozilla.geckoview:geckoview:162.0.20261204170453` as latest and release during
this check. [Firefox for Android 162.0](https://www.mozilla.org/en-US/firefox/android/162.0/releasenotes/)
is a release-channel version, **not** a security clearance. Recheck advisories and revision
currency at every candidate build. Do not resolve a moving version in Gradle.

[POM](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/geckoview-162.0.20261204170453.pom)
and [Gradle metadata](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/geckoview-162.0.20261204170453.module)
match the saved artifacts. Mozilla's [AAR checksum](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/geckoview-162.0.20261204170453.aar.sha256)
matches the 251,054,680-byte input. The upstream
[GeckoSession source at the POM revision](https://hg.mozilla.org/releases/mozilla-release/raw-file/9fa68de01c402c443a7c85fd9b4d5f6ca3405a07/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoSession.java)
matches the [sources JAR](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/geckoview-162.0.20261204170453-sources.jar)
entry byte for byte. This checks distribution provenance, not reproducibility of Mozilla's build.

| Input | SHA-256 |
|---|---|
| AAR | `5ce783e36c790be586759716aa1813050b786710875a880bc2d3e0af4a18ee91` |
| POM | `91c1d8946742f206802c715c5dd7a70141c572f5b21f752cb7eec1df4279a183` |
| Module | `c76c62348b11f3dab1f6304415070754a9751dbaeb4067a4f0675708261a79f4` |
| Sources | `ce4747655ea84c2d32fec47c2b35a2b61692a91ab6489a9a83b640bd6004c91f` |
| GeckoSession.java | `9b61fb4b0c3f4d9bf533515a7e0892fc0a70ee9944396c0b8326cf729c413cb0` |
| classes.jar | `736c6044f2bd19b829f5938274bcf6be573ddcaa3bd8701088cab09b3464052f` |
| Original ARM64 companion | `dfb827f1e7e6b7b9ab9748ec103cef1ee2554987ddc6c45c25df6e923ec08ea3` |
| Quick ARM64 companion | `f146d0427106b011cf46510ee7bed3d4e01b289de773c25b8d8071c42972ae61` |

The AAR declares min SDK 26, min compile SDK **37.2**, Kotlin stdlib 2.4.21 and
`arm64-v8a`, `armeabi-v7a`, `x86_64` native payloads. P6 used AGP 9.5.3 / Gradle 9.6 /
SDK 37.2; the AGP 8.9.2 / SDK 35 inert build cannot take this AAR. A real companion
requires a separately reviewed, checksummed toolchain and dependency graph. Do not
upgrade the main app. Reconfirm ARM64 on the target handset. API 28 is the companion's
signer floor, not evidence every API/ABI has been tested.

## Distribution obligations

GeckoView's POM declares [MPL 2.0](https://www.mozilla.org/en-US/MPL/2.0/).
The [review patch](third_party/geckoview/README.md) contains Mozilla code under MPL 2.0.
Preserve notices and license terms. Before distributing executables, provide recipients
the exact covered source, including modifications, under MPL 2.0, explain where/how to
obtain it in a timely, reasonable way, and make sure executable terms don't limit those
rights. A diff, a moving branch or this notice alone is not that source. A larger work
may use separate terms for independent code subject to MPL §3.3. See
[Mozilla's FAQ](https://www.mozilla.org/en-US/MPL/2.0/FAQ/).

Inventory the exact build's third-party terms, fonts, native dependencies and transitive
libraries separately. Retain upstream notices (including the license page in
`assets/omni.ja`) and provide accessible notices and a tested matching source link
before distribution. No claim of completed redistribution review.

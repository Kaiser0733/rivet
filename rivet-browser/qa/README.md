# E0 · offline evidence only

Run from `rivet-browser/` on JDK 17 with SDK 35 and Python 3.11+. The independent
build reads only the shared contract directories outside this root. It does not
link Gecko, include a launcher, request Internet access or enable the bridge.
The package ID is provisional pending distribution checks. The chosen artwork
must be supplied and verified before packaging; no placeholder qualifies.

```sh
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest \
  :app:processReleaseMainManifest :app:packageReleaseResources
python3 qa/verify-pair.py inert
```

The [Gradle 8.13 distribution and wrapper checksums](https://gradle.org/release-checksums/)
were checked separately. `verifyInertRuntime` runs before preBuild and matches
both runtime classpaths to the two JARs checked against Maven Central:
[Kotlin stdlib 2.1.10](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.1.10/kotlin-stdlib-2.1.10.jar)
and [annotations 13.0](https://repo.maven.apache.org/maven2/org/jetbrains/annotations/13.0/annotations-13.0.jar).
This is **not** verification of all build plugins, test dependencies or any future
engine. Revisit the guard and add independently verified dependency metadata only
when the real toolchain is reviewed.

The inert check requires both AGP merged main manifests and packaged XML resources.
It checks the single disabled, signature-protected service, narrow peer, backup and
transfer exclusions, network policy and absence of other app surfaces. It does not
verify installed signers, package collisions, Android backup behavior or Gecko networking.
[Backup policy](https://developer.android.com/identity/data/autobackup) ·
[Android log disclosure](https://developer.android.com/privacy-and-security/risks/log-info-disclosure).

For the historical [stock-engine witness](../third_party/geckoview/README.md), pass
the exact local artifacts in order. The command verifies recorded hashes and the three
source lines. It does not execute the probes, scan a new engine or certify a pair.

```sh
python3 qa/verify-pair.py p6 "$AAR" "$SOURCES_JAR" "$ORIGINAL_ARM64_APK" "$QUICK_ARM64_APK"
```

Exit 0 is **only** for matching inert policies. The known P6 evidence returns 1
(unsafe). Missing, changed or unknown artifacts return 2 (unverified). Both hold
the engine. This tool intentionally has no path to a release or sign-in verdict.

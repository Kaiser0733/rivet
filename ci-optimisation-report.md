# CI optimisation report — Android Build

Branch: `fix/ci-optimisation` · base `main` at `db03d9d8` · **not merged**.
Commits:
- `baeeb8ff` Split Android checks into cached parallel jobs with browser coverage
- `7be76489` Target app test task per shard and compile browser sources without stale UI tests
- `ef1d522f` Fix starter binding teardown race and match AGP browser resource qualifiers
- `f09e7a8d` Wait for terminal error state in coordinator tests and drop unused shard field

## Measured before/after (GitHub Actions `ubuntu-latest`)

| Run | Commit | Event | Result | Wall time | Critical path |
|---|---|---|---|---|---|
| Before (`53039846318`) | `db03d9d8` (main) | push | success | **14m27s** (21:18:04→21:32:31) | `build` 14m08s: unit tests 9m55s + lint 3m07s in one job |
| After green (`53043219448`) | `ef1d522f` | workflow_dispatch (default checks-only) | success | **5m22s** (21:44:49→21:50:11) | unit-test shard 2 5m17s; checks 2m44s; browser 54s |
| After final green (`53045640493`) | `f09e7a8d` | workflow_dispatch (default checks-only) | success | **5m24s** (22:04:49→22:10:13) | unit-test shard 4 5m14s; checks 1m05s; browser 54s |

- Wall time saved: **9m05s (about 63% shorter, 2.7× faster)** on the measured green runs.
- Baseline step breakdown: `build` job 14m08s — unit tests 9m55s (config/compile ~3m20s, tests ~7m11s), lint 3m07s; `python-checks` 22s.
- After final green breakdown: `python-checks` 26s, `browser-checks` 54s (33s Gradle compile/checks), `checks` 1m05s (45s Gradle lint + manifests/resources), `unit-tests` shards 2m54s / 3m48s / 2m14s / 5m14s; `debug-apk` skipped as intended.
- The after runs restored the Gradle cache (enhanced cache entries plus `gradle-build-cache-v2`); compile/lint tasks show `FROM-CACHE`, while every test task still executed. The first green run (`53043219448`) also restored branch build cache saved by an earlier validation dispatch; a cold-job dispatch (`53042544370`, before the final test/browser fixes) showed cold shards at ~4m40s and a cold checks job at 4m18s, still under 4m45s wall for all check jobs.

## What changed

1. **Gradle cache and config (`gradle.properties`, `app/build.gradle.kts`, workflow).**
   - Enabled `org.gradle.parallel=true`, `org.gradle.caching=true`, `org.gradle.configuration-cache=true`.
   - `setup-gradle@v6` enhanced cache stays read-only for push/PR branches and saves for the default branch and manual dispatches, so branch validation reruns reuse the merged build cache.
   - Added a pinned `~/.m2/repository/org/robolectric` cache (`robolectric-4.14.1-android-all`, ~456MB) so Robolectric's instrumented Android jars are not fetched from Maven Central on every job.
   - Test tasks opt out of build cache and up-to-date skipping (`outputs.cacheIf { false }`, `outputs.upToDateWhen { false }`): compilation and lint may be cached, but all tests execute on every CI run.
   - Pinned llama.cpp native cache and its verification/build steps remain intact, now in the gated `debug-apk` job.

2. **Parallel test splitting (`scripts/ci_test_shards.py`, `unit-tests` matrix).**
   - `unit-tests` is a 4-shard matrix (`fail-fast: false`) running `:app:testDebugUnitTest` with deterministic `--tests` patterns.
   - `scripts/ci_test_shards.py` parses top-level Kotlin test classes from source (649 classes currently), packs classes by `@Test` count, and splits `WorkspaceMirrorTest`'s 58 methods across shards because two of its methods alone take ~108s (its class is ~31% of suite time). If the source shape stops parsing cleanly, it falls back to the whole class.
   - `:terminal-emulator:testDebugUnitTest` is run in the `checks` job so its test is not dropped and the app filter never applies to the library's test task.
   - Each shard uploads its XML/report artifact (`rivet-test-results-shard-N`) with `if: always()`.

3. **Checks-only rounds (`workflow_dispatch.inputs.checks_only`).**
   - Added `checks_only` boolean input, default `true`. Push, PR and default manual dispatch remain checks-only: no APK assembly, APK verification, staging or upload.
   - The unchanged APK steps moved to a `debug-apk` job gated on `github.event_name == 'workflow_dispatch' && github.event.inputs.checks_only == 'false'` with `needs` on all check jobs. Full debug rounds still build, verify, stage and upload the APK; checks-only rounds skip the whole job.
   - `checks` combines `lintDebug`, `:terminal-emulator:testDebugUnitTest`, release/debug manifest merges and resource packaging in one Gradle invocation, then runs the existing no-APK manifest/network verification and uploads lint reports.

4. **Browser compile coverage (`browser-checks` job).**
   - New parallel job compiles `rivet-browser` debug and release main + unit-test Kotlin sources, processes debug and release main manifests, packages resources, runs all 29 `rivet-browser/qa` Python tests and `qa/verify-pair.py inert`.
   - Updated `verify-pair.py` and `test_browser_art.py` to match AGP's packaged `mipmap-*-v4` resource directories (hashes unchanged).
   - Compile coverage passes in 54s (Gradle step ~33s) without affecting the critical path.

## Quality evidence

- **All app unit tests still run and pass:** final green run `53045640493` shard artifacts: 908 + 895 + 893 + 893 = **3,589 tests, 0 failed, 0 errors, 0 skipped**. The union of test classes across the 4 shard artifacts equals the 649 classes in the baseline main run exactly. (652 XML files because `WorkspaceMirrorTest`'s methods are split across shards.)
- **Test task caching is disabled:** repeated dispatch `53043219448`/`53045640493` executed all 3,589 tests again rather than restoring cached test outputs.
- **Python checks:** 216 tests run, OK (13 skipped platform/environment-aware cases), no regression; new CI contract tests cover sharding coverage, Gradle properties/test-task cache settings, checks-only gating, caches and browser compile coverage.
- **Browser QA:** 29 tests OK; inert manifest/resource verification passes.
- **Sharding exposed two pre-existing main-dispatcher timing races**; fixed test teardown/synchronisation only, assertions unchanged:
  - `HomeStarterBindingTest`: unmount composition, drain main looper and cancel scopes before `Dispatchers.resetMain()`.
  - `PluginCoordinatorTest`: wait for terminal `error != null` state instead of only `!streaming` (matches the existing helper pattern in the same file).

## Files changed

- `.github/workflows/android-build.yml`
- `gradle.properties`
- `app/build.gradle.kts`
- `scripts/ci_test_shards.py` (new)
- `scripts/test_ci_gradle_config.py` (new)
- `scripts/test_ci_optimisation.py` (new)
- `scripts/test_ci_test_shards.py` (new)
- `scripts/test_ci_native_cache.py`
- `scripts/test_ci_parallel_jobs.py`
- `app/src/test/java/com/kaiser/rivet/ui/starter/HomeStarterBindingTest.kt`
- `app/src/test/java/com/kaiser/rivet/chat/PluginCoordinatorTest.kt`
- `rivet-browser/qa/verify-pair.py`
- `rivet-browser/qa/test_browser_art.py`
- `ci-optimisation-report.md` (this report-only commit)

## Named limitations / skipped

- **Qualified GeckoView browser sources are not compiled:** `rivet-browser/app/src/qualified` needs the reviewed private GeckoView API/engine artifact pinned in `rivet-browser/app/build.gradle.kts`; public CI covers the inert debug/release app + test compilation and policy tests only.
- **Rivet Browser unit tests are compiled but not executed in CI:** when wired to `:app:testDebugUnitTest`/`testReleaseUnitTest`, 9 tests in 6 classes (`BrowserBridgeRecoveryJiTTest`, `BrowserLauncherJiTTest`, `CompanionAgentDriveJiTTest`, `CompanionHJiTTest`) failed pre-existing on `main` with stale UI expectations. They were not run or edited (assertions not weakened); only compile coverage and the passing 29-test QA suite are enforced.
- **Full `debug-apk` dispatch was not exercised** in these checks-only runs; its steps are the previous workflow's APK steps moved behind the `checks_only=false` gate, with the llama.cpp native cache key now including the updated workflow hash (one cold native rebuild expected on first full round).
- **No merge, PR, tag, signing or release** was performed. The final report commit follows the green code/test head `f09e7a8d`.

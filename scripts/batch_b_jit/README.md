# Batch B matched behavioral checks

Use `ledger.json` with the exact parent commit and candidate **Git tree** it names. The publication path may issue a different commit ID for identical content. The local candidate commit is provenance only; replay uses the tested tree, which must be present in your clone. The candidate's nine test sources and three supplemental files here are the **only** overlays. Both sides get the same twelve source files. No main source, asset, or build logic is overlaid. These are 62 method executions on each side, including several witnesses of the same missing UI or catalogue. The three supplemental files contribute 14 methods outside the regular suite; the other 48 overlap that suite.

The recorded run used the Gradle debug unit-test classpath, Kotlin 2.1.10 with Compose and test friendship, and JUnitCore 4.13.2. Fresh Gradle replay below runs the same methods through a different runner. It expects Python 3, Git, JDK 21, Android SDK 35, cached Gradle 8.13 and dependencies, and the Robolectric SDK artifacts. Point `RIVET_INIT_SCRIPT` at an optional local Gradle init script supplying the offline Robolectric dependency directory. No model, actual credential, browser, remote API, APK, or phone is used.

From the repository root:

```bash
python3 scripts/batch_b_jit/replay.py
```

Use `--inputs-only` to verify the pinned trees and stage both overlays without running Gradle. This is not a test result.

A matched result requires exactly A: 22 named assertion failures and 40 passes, B: all 62 passes. The verifier rejects absent, extra, duplicated, skipped, errored or wrong-side methods. It also checks the first relevant failing source line, not just a nonzero exit. Missing SDKs, compile failures, linkage errors or timeouts are not parent witnesses. An old worker retaining one copy of an unchanged, allowed guide is a passing control. The Stop test deliberately pauses a second worker’s admission before checking the first worker’s published and stored outcome. Its paired scope-revocation control must still fail the operation, with no model call. The two pack UI methods both fail on A's missing Plugins row, not two independent defects.

The ordinary HTTP checks replace only the clock value and compare the remaining serialized request. The route probe measures normalized request **components** before a provider's template and logs Rivet estimates; worker figures count joined message text. These are not interchangeable byte measures and neither estimates nor raw lengths establish provider cost, actual cached-token reuse, on-device template behavior or task quality.

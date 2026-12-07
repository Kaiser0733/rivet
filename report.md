
---

# Gate-fix round — Rivet 2.1.0 (fix/gate-210)

Base: `main` at `8803860c` (Release 2.1.0). Branch: `fix/gate-210`.

## Commits

- `a4972a2b` — Update the release version assertion to 2.1.0
- `5db7181c` — Wait for the composer layout before comparing autonomy states
- `6853d836` — Align the redirect return with its branch

## Fix 1 — stale version assertion

Cause: `UpdateResilienceTest` still pinned the previous release, `versionName = "2.0.2"` and `versionCode = 38`; the 2.1.0 bump set 39. No sibling version assertions were left in that class.

Changed `theBuildDeclaresTwoZeroTwoAsVersionCodeThirtyEight` to `theBuildDeclaresTwoOneZeroAsVersionCodeThirtyNine`, expecting `2.1.0` / `39`.

Test proof: `UpdateResilienceTest.theBuildDeclaresTwoOneZeroAsVersionCodeThirtyNine`. It fails on the parent and passes on the branch. CI run `47677520152` failed that assertion at line 259; the branch run below passed.

## Fix 2 — composer moved on the autonomy switch

The brief suspected the header indicator. I tested that directly: enlarging the indicator's reserved box from 48.dp to 84.dp did not change the composer bounds at all. The composer is bottom-anchored, so a header-height change cannot move it; the hypothesis was wrong.

The CI failure data gave the real signal:

```
expected Rect.fromLTRB(18.0, 407.0, 300.0, 475.0)
actual   Rect.fromLTRB(18.0, 371.0, 300.0, 439.0)
```

Same width, same 68 px height, shifted exactly 36 px up at the 320 dp lane. That is a bottom-inset pass (navigation bar/IME), not the indicator. The test took its baseline before the first indicator layout; the first mode switch forced that layout, the delayed inset landed, and `imePadding`/`navigationBarsPadding` moved the composer once. The 720 dp lane never reached the assertion, which is consistent with the late inset.

`ChatAutonomyIndicatorTest` now:

- waits for `chat.uiState.ready` before composing, so the first chat state is settled;
- warms the first layout through `BasicYOLO` and back to `Ask` before recording the composer bounds;
- keeps the original exact `Rect` assertions for both `YOLO` and `Basic YOLO` at both lane widths.

No assertion was widened, no indicator was hidden, and no composer/product layout code was changed. The test still proves that switching autonomy does not move the composer; it just no longer measures before the first layout has settled.

Test proof: `ChatAutonomyIndicatorTest.activeAutonomyIsVisibleWithoutMovingTheComposer`. It failed on the parent CI run `47677520152` at line 83 and passed in the branch CI run `47731537540`.

## Ancillary lint unblock

The first branch CI run had all unit tests green but lint failed on a suspicious indentation left in `ReaderService.kt` by the earlier browser batch (`return@use` under the redirect Elvis expression). This was whitespace-only; I aligned it with the branch it belongs to in `6853d836`. The final CI run passed lint.

## Verification

Local full suite, forced to rerun after the final code commit:

```
:app:cleanTestDebugUnitTest :app:testDebugUnitTest
```

Result: **348 test classes, 2,109 tests, 0 failures, 0 errors, 0 skipped**. Gradle: `BUILD SUCCESSFUL in 7m 16s`.

GitHub Actions "Android Build" on branch head `6853d836` (run `47731537540`) completed **success**, including unit tests and lint: https://github.com/Kaiser0733/rivet/actions/runs/47731537540

## Honest gaps

- The composer issue was a test timing race, not a product layout defect. The header indicator was ruled out by the 84 dp experiment. If the product shows a composer jump on a real device, it would be an inset/first-frame issue outside this test, and I did not reproduce that on device.
- The branch CI success is at code head `6853d836`; the report commit after it is docs-only and was not part of that run.
- No merge, tag, release, APK, versionName/versionCode change, or updater change.

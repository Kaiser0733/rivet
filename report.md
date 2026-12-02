# Pre-release audit fixes

`fix/audit` starts at `e3a134ac`. The parent tests used that tree's app code and the new fixtures. Logs and the local source bundle are under `.scratch/audit/`.

## Fixes and parent evidence

| Finding | Change | JiTTest and parent failure |
| --- | --- | --- |
| H1 | `3f214da0`. `SafWorkspace.writeFileFrom` refuses a replacement before opening `rwt` when the original did not fit in the 8 MiB rollback buffer. It keeps the hash check and permits large new files. | `SafWorkspaceTest.uncapturedLargeOriginalIsNeverTruncated` supplies an input that fails after the would-be truncate. The original was empty on the parent. |
| M1 | `2a49209a`, `0bd959d0`. An unmatched phone capture start with no active capture promotes and stops the service. Android 14 and later use the declared short-service type because a stale request has no projection consent. An already foreground capture keeps its notification and work. | `PhoneCaptureNotificationTest.staleArmSatisfiesTheForegroundStartBeforeStopping` found no foreground promotion on the parent on SDK 33 and 35. The branch test checks the promotion ID and shutdown after the notification is removed. |
| M2 | `188ca00f`. `SkillInstaller` caps ZIPs at 4,096 total entries before looking up names, then streams the enumeration in the candidate and reader paths. The per-skill file and byte limits still apply. | `SkillInstallTest.zipEntryLimitAppliesBeforeChoosingOrReadingASkill` built a ZIP with one valid skill and 4,096 unrelated directory entries. The parent candidate scan accepted it. The branch checks both entry points. |
| M3 | `140e9376`. `SpendStore` serializes run-total writes and clears on IO. `ProvidersViewModel` encrypts and commits API keys on IO. `ChatViewModel` updates the spend ledger and display on Main and awaits persistence. | `SpendStoreTest.runTotalsCommitOffTheCallingThread` recorded the commit on the caller. `ProvidersViewModelSubagentPoolTest.apiKeyEncryptionRunsOffMainAndSaveCompletesOnMain` recorded encryption on the UI thread. |
| M4 | `ff30c4f1`, `c109db3c`. `SessionRunRegistry` retains browser sessions for viewed chats and active turns. `BrowserRuntime` discards sessions for closed projects and `BrowserSession` unregisters their callbacks, ends the session and lets the renderer teardown finish. | `ChatViewModelTest.switchingProjectsDiscardsTheClosedBrowser` found the old project's bookmark writer still attached on the parent. It also checks that reopening the project creates a new session. The previous suite assertion required in-memory identity. `eachProjectKeepsItsOwnBrowserTabs` now checks that saved tabs return and stay isolated by project. |
| M5 | `5ce45b35`, `d6e6af0b`. Worker bodies run on Default. Updates and browser interactions return to the coordinator dispatcher, which is Main in the app. | `SubagentSupervisorTest.workerBodyLeavesTheCoordinatorDispatcher` found the worker's provider construction on the coordinator thread. |
| M13 | `188ca00f`. `SkillInstaller` serializes installs, moves the old directory aside and restores it if staging cannot be renamed into place. The backup survives a process interruption and is recovered on the next install for that skill. | `SkillInstallTest.failedInstallRenameRestoresTheInstalledSkill` uses a payload with no staged files. The installed `SKILL.md` disappeared on the parent. |
| L2 | `784d3753`. The provider settings error uses one sentence. | The existing `ProvidersViewModelSubagentPoolTest.rapidPoolUpdatesSerializeCleanlyWithoutOutOfOrderClobberAndSurfaceSaveErrors` checks the exact copy. It found the old second sentence on the parent. |
| B1 | `0e0c64ab`. The release workflow creates a source bundle after the existing APK verification and attaches both files to the draft. BusyBox, Git and the bundle share the archive source list. The bundle contains the six archives plus the build files, patches, configuration and recipes. A download or archive check failure stops the workflow before draft creation. The README and notices describe the release asset. | `ToolchainSourcesTest.test_release_attaches_corresponding_source_with_the_apk` found no bundle step on the parent. Two additional tests exercise actual bundle assembly with archive fixtures and a failed download. |

## Cleanup and notices

- H3 `c4641f27` removes the two internal audit documents from the root.
- M6 `557cd65d` removes the unused 3,946,862-byte chat background. Searches found no resource reference or dynamic lookup for its name.
- M7 `281c6c67` removes `round3/` and updates the Markdown parser comment to point to the current check.
- M8 `6ca78319` replaces the BusyBox, CPython and Git recipe history with checkout-relative build instructions. The CPython recipe retains the cross-compile flags and the packaging layout.
- M9 `b7adca35`, `ce006e38` remove the listed APIs and their unreferenced backing fields and JNI export after checking callers. The palette script had been pinning the two dead schemes. It now checks the live schemes and keeps the same contrast thresholds.
- M14 and L7 `c372e715` put the Python environment note on the intended function and remove the orphaned browser block and the mirror narration.
- L1 `40f36787` deletes only the two commented-out vendored blocks named in the audit.
- M10 `538b8d0b` includes the MIT text from the jsoup 1.18.3 tag. [Upstream licence](https://raw.githubusercontent.com/jhy/jsoup/jsoup-1.18.3/LICENSE)
- M11 `e802fa3b` adds the OpenSSL 3.3.2 attribution and the full notices for libcurl 8.23.0, Expat 2.10.0 and PCRE2 10.49. The PCRE2 notice includes its JIT compiler. [OpenSSL attribution](https://raw.githubusercontent.com/openssl/openssl/openssl-3.3.2/README.md)
- M12 `b0476aa7` uses a dynamic latest-release badge and links the download to `releases/latest`.

## Verification

- All nine app JiTTest methods in the table passed with JVM assertions enabled. The phone capture method ran on SDK 33 and 35. Its class passed all three cases, versus two failures on the parent.
- Terminal emulator JVM tests passed 2 of 2. The Python tooling suite passed all 103 tests, including all three source bundle checks. Both changed workflows parsed, and the three changed shell scripts passed `bash -n`.
- The bundle script fetched and validated the six real pinned upstream archives, then assembled a 34,942,348-byte source asset. The final archive includes the GPL text, BusyBox config, Git build script and patches, toolchain workflow and rewritten recipes.
- The full app JVM suite ran with assertions enabled using local JUnit and Robolectric. **2,009 passed, zero failures, zero ignored.**

## Honest gaps

- The service test observes foreground promotion and shutdown in Robolectric. Android's start timeout and the media-projection and short-service permissions still need a phone check, including a stale ARM, a duplicate ARM during capture, and a successful screenshot. [Android foreground service requirements](https://developer.android.com/about/versions/14/changes/fgs-types-required)
- H1 chooses the audit's refusal option for uncaptured originals. Large files can be saved under a new name. The tests use a fake SAF provider, and they do not simulate a provider that fails both a small write and its rollback.
- The browser test covers project switching and instance disposal. WebView and renderer process reclamation still need a phone check.
- The source bundle was assembled locally. Draft publication, a native rebuild from the bundle, and a signed release build remain unverified.
- H2 is a deliberate skip. The owner accepted the `startTurnNow` DEX risk for this release. Verification requires sending in an installed release build on a real device. B2 and L3, L5 and L6 were outside this batch.


## Gate follow-up 46850148282

The CI XML places the timeout at `ChatViewModelTest.kt:156`, while waiting for the fixture's original chat ID on the return to project A. The unchanged test reproduced that timeout twice in 20 repeats in one local JVM. The traced return reached a ready UI in A with loading cleared, a browser bound to A, and a different chat ID. `BrowserRuntime` removes the closed session before disposal. The renderer joins run in the browser's own coroutine, and project selection does not wait on them. The trace ended after the switch and disposal, so the timeout came from the test's ID predicate.

The fixture saved a legacy workspace selection before the first database call. `CodingSessions.migrate` used that preference to insert `Previous conversation` in A, and `create` immediately added the explicit chat in A. `ChatViewModel.openProject` chooses the matching chat with the maximum `updatedAt`. A failing local trace recorded identical `updatedAt` values for both A chats and showed the migrated row winning the tie. The fixture now creates its chat before saving the folder preference and asserts that A contains exactly one chat. The test still checks that switching projects discards the original browser and reopening A creates a new instance.

The corrected test passed all 20 repeated runs in one JVM with assertions enabled. `eachProjectKeepsItsOwnBrowserTabs` passed in the same run. This is a fixture-only fix. CI on the follow-up commit remains unverified.

## Gate follow-up 46853648723

The unit tests passed. The later process-service boundary step failed because the debug validator required the exact `mediaProjection` mask (`0x20`). The release validator required the exact text `mediaProjection`. The manifest correctly declares both `mediaProjection` and `shortService`. The capture service uses `mediaProjection` for a real capture and the short-service type to acknowledge and stop a stale start on Android 14 and later without requesting projection consent.

Both validators now require `mediaProjection` and allow only `shortService` alongside it. The new JiTTests reproduced the old failure for the combined mask, the symbolic debug value, and the release manifest. The updated checks reject a short-service-only declaration and unrelated types, including `dataSync` alongside the two valid types. The existing service identity, export, and permission checks still apply.

The boundary CLI passed using the cached debug APK and a freshly merged release manifest. Replaying the debug APK's AAPT output with the combined mask `0x820` passed. The same replay rejected `0x800` and `0x821`. All 28 manifest tests, 105 Python tests, and three `PhoneCaptureNotificationTest` cases passed locally. Fresh CI and on-device service behavior remain unverified.

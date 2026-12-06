# Video attachment UX

Branch `fix/video-attach-ux` starts at `9f934c04`.

## F1 — One video tile

Commits `ef620e6d` and `4ba76dd9` give the composer and transcript the same video tile with the file name, duration, and one thumbnail. The frame route uses its first sampled frame. The native route loads a thumbnail from the saved video. A missing thumbnail falls back to the attachment icon.

The saved message carries video presentation metadata alongside the original model text, frame paths, and media inputs. Earlier messages are recognized from the stored video note and their frame or native-media inputs. The provider still gets the original note, inbox path, and frames in order. Baseline provider preparation encoded user images only from a trailing user message. It now also hydrates the retained video frames when replaying history, and the context estimate counts those frames.

## F2 — Preparing from the pick

Commits `3cff031d` and `99efad16` create the composer row as soon as the picker callback returns. When the document provider supplies a display name, it replaces the provisional name before the copy starts. The same row shows progress through copy and preparation, then receives the ready attachment. A refused pick removes its row and keeps the refusal notice.

Send uses the existing conversation queue and waits until that draft's preparing attachments settle. The queue snapshots the finished draft after the wait.

## Verification

- Parent checks used the cached app classes with sources matching `9f934c04`. Between that build and the parent, main changed the app's release version and removed the previous worker report.
- The saved-video transcript test passed its provider text and frame assertions on the parent, then failed because the chat row exposed the technical note. The replay fixture found zero video frames in the parent's historical provider payload.
- All three picker tests failed on the parent at the first attachment assertion. The composer was empty while the copy was blocked.
- The first full run passed 2,081 of 2,085 app tests. Three picker checks exposed a missing-metadata case where the fallback overwrote a useful picker name. All three passed in a focused rerun after preserving that name. The fourth failure was a release identity test still expecting 2.0.0 and build 36. Commit `01042e01` aligns that test with the pinned base, which already declares 2.0.1 and build 37.
- The final Gradle 8.13 run at `01042e01` finished with `BUILD SUCCESSFUL` in 14m 48s. JUnit XML reports 2,085 app unit tests passed across 344 classes, with zero failures and zero skips. All seven attachment tests passed. The terminal-emulator task was up to date from this branch's first run, which passed both tests. The toolchain module had no unit-test sources.

## Unverified on a device

The tests use Robolectric and fake provider encoders. Physical-device picker rendering, native video thumbnail decoding, and live provider requests remain unverified.

## F3 — Image-count ceiling

Commit `6d6d9b7c` learns the image ceiling a provider enforces. `ProviderConfig.imageCountLearning` stores `ImageCountLearning(baseUrl, maxImages, expiresAt)` per model, scoped to the endpoint and expiring after 90 days like the vision observation; `withEndpoint` clears it. A manual vision setting always wins: the learned value is ignored while `manualVisionForModel` returns a setting, and no new observation is written.

`OpenAiCompatibleClient` retries once when a 400 response either says the input was rejected by content safety screening or names an image-count limit, and only when the request carries more than eight images. The retry thins video frames evenly to at most eight, keeping the first and last sampled frame. Other errors are not retried, a second failure surfaces the provider error, and a successful retry records the observed ceiling. Later video preparation in `AttachmentIntake` and the `read_video` path samples at or under that ceiling; videos without a learned ceiling still sample up to 20 frames.

`OpenAiVisionTrialTest.anImageCountScreeningRejectionThinsVideoFramesAndKeepsTheCap` sends 20 video frames, rejects the first request with the screening text, succeeds at eight after the retry, then builds a fresh client from the persisted provider store and observes eight images in the next request. On `3e90e405` that test failed with `ProviderError$ProviderMessage: input rejected by content safety screening`; it passes now with the other two tests in the class. `ImageCountCapTest` adds six checks for classifier strictness, the manual-setting guard, endpoint and expiry scoping, config serialization, capped sampling, first/last-preserving thinning, and capped frame encoding.

## F4 — App-private run journal

Commit `369b4a72` makes `RunJournal` write and read only the private `filesDir/run-journal/<workspaceKey>` directory. The workspace mirror and the read fallback are gone, and `save` no longer has a mirror flag. A journal constructed with the old project storage treats it only as a one-time import source: on the first load, records, or recovery it reads each `.rivet/runs/<id>/run.json` that decodes as a `RunRecord`, copies it into private storage when absent there or newer than the private copy, then deletes that `run.json`. Only files ending in `run.json` under `.rivet/runs` can be deleted; invalid records and missing files are skipped, and a partly failed migration is retried on the next open. Paused and interrupted legacy runs become resumable through the normal recovery path.

`ChatViewModel.workspaceRunJournal` still passes `ProjectRunStorage(files)`, but as the constructor's `legacyProject` import source, not as a mirror or read fallback. Keeping that parameter is what lets the JiTTest construct the pre-2.0.1 layout through the old public constructor; the production journal never writes to it and never reads it after import.

`RunJournalTest.savingARunWritesNothingToTheWorkspaceStorage` and `aLegacyWorkspaceRunIsImportedOnceAndItsMirrorFileRemoved` failed on `3e90e405` (12 tests, 2 failures: a workspace copy appeared on save, and a workspace-only run was visible without being imported). Both pass after the change (12 tests). `ProjectStateFilesTest.aLegacyWorkspaceRunJournalIsImportedAndTheMirrorRemoved` replaces the old test that expected the mirror; it imports through the real SAF test provider and passes (3 tests).

## Verification

- F3 red on `3e90e405`: `OpenAiVisionTrialTest` ran 3 tests with 1 failure, the new test failing on the screening error. F4 red on `3e90e405`: `RunJournalTest` ran 12 tests with 2 failures, both new tests.
- F3 green after: `OpenAiVisionTrialTest` plus `ImageCountCapTest`, 9 tests, zero failures. F4 green after: `RunJournalTest` 12 tests and `ProjectStateFilesTest` 3 tests, zero failures.
- A focused run of the affected provider, agent, and video-transcript classes passed 102 tests with zero failures.
- The full app unit suite passed: `BUILD SUCCESSFUL` in 14m 30s, 2,094 tests across 345 classes, zero failures, zero skips (2,085 before this work plus the 9 new tests). The offline Gradle task needed six missing module stand-ins supplied through the scratch `runtime.init.gradle`; the test task itself ran normally.
- The first full attempt failed one unrelated `WorkspaceMirrorTest` unicode-name test because this shell started with a POSIX locale, so the JVM could not encode `δ`. The rerun under `C.UTF-8` with UTF-8 file encoding passed the whole suite.

## Backward compatibility

Old provider JSON still decodes because the new map has a default and the store ignores unknown keys. Old manual vision settings keep priority, and old per-session model selections are untouched. Existing private run journals are unchanged; legacy workspace runs are copied before their mirror file is deleted, and nothing else under `.rivet` is read, written, or removed. Checkpoint code already excluded `.rivet/runs`.

## Unverified on a device

- No physical-device upgrade from 2.0.1 was performed. The legacy layout is simulated with `DirectoryRunStorage` and the SAF test provider; real document-provider delete and permission behavior is unverified.
- No live provider request was made. The classifier uses the observed NVIDIA screening message and common count-limit wording; a provider that words the limit differently will surface its error unchanged.
- Thinning only reduces video frames. A request that is over the ceiling because of many shared non-frame images cannot be reduced and surfaces the provider error rather than dropping those images.
- No device UI pass was done for the attach progress or recovered-run flow.

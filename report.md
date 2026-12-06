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

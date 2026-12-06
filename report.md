# Unified limits system — fix/limits-system

Base: `dabda3a4` (main). Branch: `fix/limits-system`.

## Commits

- `06052e4d` — Add the auto-detector audit and limits design
- `480ffa54` — Report model limit confidence honestly
- `7e2928ea` — Budget every model call and stop when the context cannot fit
- `3fff40cb` — Attempt input the provider has not ruled out
- `753cc066` — Summarise switch-downs in chunks and bound compaction
- `512fe6f5` — Spill oversized results and retry an output cap once
- `6e837d0d` — Land shared files as chips instead of inline text

## What changed

### Limit resolution and confidence (`480ffa54`)

- Added `LimitConfidence` (`Verified`, `Published`, `Curated`, `Measured`, `Provisional`, `LowerBound`, `Guess`) and exposed it on every resolved input/output limit (`ModelLimits.kt`).
- `ResolvedModelLimits` now separates three questions: where the number came from (`LimitSource`), whether it is strong enough to drive a proactive compaction (`preCompactAllowed`), and whether the window is actually known (`windowKnown`).
- Removed the usage-floor tier jump. A successful 100K request no longer silently becomes a 131,072 window with a ~100,800 trigger. Usage remains a lower bound; it does not invent a window and is no longer a promoted `LimitSource`.
- A learned cap is `Provisional` for the first rejection and `Measured` after a matching confirmation. A provisional cap may be used for the forced retry in the same turn, but it cannot drive a proactive compaction or a percentage meter in a later turn. This is the deliberate reading of “one failed request ever”: a single unconfirmed error is not enough to pretend the endpoint is proven.
- A canonical model-table row is `Curated`, but for an OpenAI-compatible endpoint with no recognized provider key it is a hint: it never allows a proactive compaction and is not displayed as a measured percentage. First-party/provider-scoped table rows remain actionable.
- Provider metadata now carries input semantics (`InputOnly` / `TotalWindow`) and learning persists `contextKind`, so a Gemini-style input-only cap does not reserve generation room while a combined OpenAI-style cap does.
- A verified rejection still acts as a hard ceiling below a published or cached higher value. Without that, a stale cached cap would make every retry repeat the same over-limit request. This is the one place the resolver intentionally prefers a measured number over publication order; it is called out because the brief's ordering and the design's retry rule meet here.
- `ProviderError.ContextUnfit` added with a plain user-facing explanation and no provider wire text.

Files: `ModelLimits.kt`, `ProviderConfig.kt`, `ProviderError.kt`, `Http.kt`, `ModelLimitLearningPolicy.kt`.

### Budget and compaction (`7e2928ea`)

- Every model call now passes through `ContextBudget.assess`: calibrated input + 2% margin (clamped 512–2,048 tokens) + generation reserve must fit the cap before the call.
- Generation reserve follows cap semantics: 0 for `InputOnly`, the requested/manual output for a combined cap, and a bounded default only when no output request is available. Table output capability is not treated as the amount we are about to generate.
- Added `TokenCalibration` fed by provider-reported input usage. Text, code, base64, and image classes are separate; each update is smoothed and clamped to 0.5–2.0, so one noisy report cannot double or halve the estimate. Chat and worker turns feed reported usage back.
- Compaction target is growth-based: cap − reserve − margin − 3× the recent high-end net growth, floored at the smallest valid projection. The target is never above the ceiling, and the result is re-estimated after the attempt.
- The old 7/8-of-512-KiB byte trigger is gone. The normal gate is token budget; serialized storage now has an 8 MiB emergency guard only (`AgentSessionCodec.kt`). A 600 KB / ~200K-token session inside a known 1M window is sent unchanged.
- When the smallest projection cannot fit, `ContextPreparation` records the failure and throws `ProviderError.ContextUnfit` instead of sending an over-limit request, truncating a message, or looping. `AgentLoop` propagates that refusal; the original transcript and full event log stay untouched.
- Manual compaction with nothing worth compacting remains a no-op. Manual compaction that cannot fit reports the same clear error.
- Unknown windows are not proactively compacted at 100K, and the context meter now shows `~N tokens · window unknown` instead of a fabricated percentage.

Files: `ContextBudget.kt`, `ContextPreparation.kt`, `TokenCalibration.kt`, `AgentSessionCodec.kt`, `AgentLoop.kt`, `ChatViewModel.kt`, `WorkerRunner.kt`, `ContextMeter.kt`.

### Capability attempts (`3fff40cb`)

- Unknown vision capability now attempts the image instead of dropping it. Only an explicit “image input is not supported” / “does not support vision” style refusal marks a model text-only; “image is too large”, “invalid image data”, and similar errors do not.
- The same rule is applied to other input modalities (`InputCapability`, `ProviderMediaAttachments`): an unknown modality is attempted, a known-false one is omitted, and only an explicit capability rejection teaches the negative.
- Provider editor labels no longer present a canonical catalog estimate as a detected endpoint value; unknown windows say they will be learned from the first limit error, and provisional learned caps are not sold as measured.
- Context meter hides the percentage when the window is unknown.

Files: `VisionCapability.kt`, `InputCapability.kt`, `ProjectImageRead.kt`, `ProviderMediaAttachments.kt`, `ui/chat/ContextMeter.kt`, `ui/provider/ProviderEditor.kt`.

## Mandatory cases

| Required case | Test | Result |
|---|---|---|
| Unknown 1M model is not compacted at ~100K | `ContextPreparationTest.anUnknownLargeModelIsNotCompactedAtOneHundredThousandTokens`; `ContextBudgetTest.aGuessedLargeWindowIsNotCompactedAtOneHundredThousandTokens` | Pass |
| Switch-down rescue never bricks and never silently truncates | `ContextPreparationTest.switchingDownToAWindowThatCannotHoldTheNewestRequestFailsCleanly`; `ContextPreparationTest.latestUserTooLargeForTheSmallestProjectionStopsCleanly`; `ContextPreparationTest.aRequestTooLargeForTheSmallestProjectionStopsBeforeProvider` | Pass; each asserts `ContextUnfit`, unchanged transcript, zero provider calls |
| A vague 400 teaches nothing | `ModelLimitLearningPolicyTest.aVagueOverflowTeachesNothing` | Pass |
| One generic image error does not mark a model text-only | `VisionSerializationTest.onlyAnExplicitCapabilityRefusalCountsAsVisionRejection` | Pass; generic “too large”/“invalid data” return null, explicit refusal returns a rejection |
| A >512 KiB session inside a known window is not byte-compacted | `ContextPreparationTest.aFormerByteThresholdDoesNotCompactAKnownLargeWindow` (600 KB, manual 1M window) | Pass; no summary request, transcript unchanged |

Additional coverage: `ContextBudgetTest.aPerCallGateUsesCalibrationNotTheRawByteEstimate`, `ContextBudgetTest.inputOnlyCapsDoNotReserveGenerationRoom`, `ContextBudgetTest.compactionTriggersBeforeTheCeilingAndAimsLowerStill`, `TokenCalibrationTest`, `ContextMeterTest`, `ChatViewModelTest.aCloudRequestOverTheKnownWindowStopsBeforeTheProvider`.

## Tests actually run

Full unit suite, final run after all fixes:

```
LC_ALL=C.UTF-8 LANG=C.UTF-8 \
JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true' \
TMPDIR=.gradle/vision-verification/tmp \
RIVET_TEST_TMP=.gradle/vision-verification/tmp \
GRADLE_USER_HOME=.gradle-home2 JAVA_HOME=.jdk17 \
ANDROID_HOME=/home/hatch/android-sdk ANDROID_USER_HOME=.android-home \
/home/hatch/gradle-8.13/bin/gradle --offline --no-daemon --max-workers=1 \
  -I .gradle/vision-verification/runtime.init.gradle -I .init-local-m2.gradle \
  :app:testDebugUnitTest
```

Result from `app/build/test-results/testDebugUnitTest`: **347 test classes, 2,113 tests, 0 failures, 0 errors, 0 skipped**. Gradle: `BUILD SUCCESSFUL in 7m 50s`.

Earlier focused runs (during development, before the final full run) were green for the changed suites; the final full run above is the authoritative result.

## Gap closure — second pass

The five gaps from the first report are now implemented and tested. Commits: `753cc066`, `512fe6f5`, `6e837d0d`.

### 1. Generalized tool-output spill (`512fe6f5`)

- `ToolOutputStore` writes any oversized, already-redacted tool result to app-private storage and returns an id.
- `AgentLoop.boundResult` now stores the full body at insertion time and puts `output_id`, `fetch`, `original_bytes`, and a bounded `excerpt` in the transcript. The existing head/tail fallback remains only if storage fails.
- `read_tool_output` is a real tool with `output_id`, `offset`, and `limit`; it pages the stored body and returns `next_offset` until complete. Compaction's `prunedContent` already preserves `output_id`, so a pruned marker still has a live fetch id.
- Chat coordinator passes the store and read callback through `ChatViewModel`. Tests: `AgentLoopTest.aHugeNonCommandResultIsStoredAndCanBeFetchedInFull`, `AgentToolExecutorTest.readToolOutputPagesTheStoredFullBody`.

### 2. Multi-chunk switch-down summary (`753cc066`)

- `AgentContext.summaryChunks` splits removed complete groups into budget-sized chunks without dropping a group or cutting a tool pair.
- `ContextPreparation.mergeCheckpoint` summarises each chunk, merges each checkpoint in order, then pins exact user anchors. `TaskCheckpoint` now keeps up to 16 quotes and treats `constraint`, `must`, `exact`, and `keep` wording as pinned so an exact requirement is not pushed out by newer chatter.
- The smallest-request failure path still stops with `ContextUnfit` and leaves the original transcript untouched. Test: `ContextPreparationTest.aMultiChunkSwitchDownKeepsTheStatedConstraintVerbatim` (asserts more than one summary request, each removed chunk offered, exact constraint in the checkpoint, latest request retained).

### 3. Same-turn output-limit retry (`512fe6f5`)

- `AgentRequest.outputLimitOverride` is applied by the OpenAI-compatible, Gemini, and Anthropic request builders.
- On `OutputLimitExceeded` with a positive reported cap, no streamed text, and no prior retry in that model step, `AgentLoop` learns the cap, applies the override, resets previews, and resends once. A partial answer is never retried and never doubled.
- Tests: `AgentLoopTest.outputLimitRetriesOnceWithTheClampedCapAndNoDoubledText`, `AgentLoopTest.aPartialAnswerIsNeverRetriedAfterAnOutputLimit`.

### 4. One-committed-compaction guard (`753cc066`)

- `OneCompactionGuard` is reset at the start of every `ContextPreparation.prepare` call and is claimed inside `commit`; a second commit throws `compaction_already_committed`.
- Test: `OneCompactionGuardTest.aSecondCommitInTheSameModelCallIsRefused`.

### 5. Shared-file chip (`6e837d0d`)

- A shared text file now becomes `Shared file `inbox/name` (size).`; its body is not placed in the user message. The model reaches the content only through `read_file`/file tools against the session inbox.
- No migration is performed. Old sessions carrying an inline dump still load and render unchanged; test `AttachmentIntakeTest.anOldInlineSharedFileMessageStillLoadsUnchanged` plus the existing codec/storage tests.
- New tests: `AttachmentIntakeTest.aSharedTextFileEntersTheRequestAsAChipNotInlineContent`, updated `ChatViewModelTest` pick/send tests that assert the outgoing message does not contain the file body.

The coordinator prompt baseline grew by the new `read_tool_output` definition; the pinned numbers in `CoordinatorBudgetTest` were updated to 7,908 / 7,894 and 49%.

## Honest gaps after closure

- **Worker tool-output wiring is not complete.** The generic spill lives in `AgentLoop`, but `WorkerRunner`'s executor path does not receive a `ToolOutputStore` callback; worker tool results still use the insertion cap without a fetch id. The coordinator/chat path is wired.
- `read_tool_output` is paged, so a very large stored body is fetched in full across several tool calls rather than one unbounded response. This is deliberate: it keeps `MAX_TOOL_RESULT_BYTES` as the transcript economy limit.
- The spill directory is append-only; there is no age/size cleanup for stored tool outputs.
- Multi-chunk summarisation lives in `ContextPreparation`; it is not a generic summariser API. The chunk count is bounded by the removed history, not by an explicit per-turn call cap.
- Parent-commit JiTTest proof was not rerun in this environment. The new tests target the pre-fix behaviour (inline dump, single summary, duplicated retry, second commit, unfetchable trim) and the full branch suite is green; I did not create a parent worktree after the restart.
- The output-limit retry is intentionally one attempt per model step and only with an empty visible answer. A provider that keeps rejecting the cap still surfaces the error after learning it.

## Honest gaps from the first pass (superseded)

- **General tool-output spill is not implemented.** Command output already has the existing `output_id` cache, and compaction preserves that id. Tool results that are oversized at insertion still use the existing head/tail cap (`AgentLoop.MAX_TOOL_RESULT_BYTES`), not a new app-private full-output store with a fetch tool. I did not raise the cap (repo law) and did not add the store.
- **Switch-down uses one bounded summary pass, not chunked summarisation.** It preserves the original transcript, constraints, latest user request, and active tool state, and it cleanly refuses when the smallest projection cannot fit. It does not split a very large removed history into multiple summarisation calls.
- **No same-turn generation-limit retry.** Output caps are resolved independently, learned from explicit output errors, and sent as the requested output limit, but a `max_tokens` rejection surfaces to the user and saves the learned cap rather than retrying the same turn with a smaller generation request.
- **At-most-one committed compaction is not enforced by a counter.** The code has one final commit path, but it can attempt a bounded second plan after a failed first attempt; no test asserts a hard attempt counter.
- **JiTTest parent proof was not rerun in this environment.** The new tests are written to exercise the old behavior (unknown compaction, byte-trigger compaction, silent oversized send, generic-image text-only learning) and would fail on `dabda3a4`, but I did not create a separate parent worktree and run them there after the restart. The full green suite above is on this branch only.
- The app still has no explicit “start over lossy” button. `ContextUnfit` offers settings/model switching or a new conversation, which is the non-destructive minimum; a one-tap lossy restart was not added.

## Scope

No `versionName` / `versionCode` change, no self-updater change, no merge, no tag, no release, no APK, no main/batch commit.

---

# Browser hands batch — fix/browser-hands

Base: `fix/limits-system` tip `9507bf46`. Branch: `fix/browser-hands`.

## Commits

- `89eb6694` — Resolve browser type fields and let sign-ins load
- `b5207436` — Spill oversized worker tool results too

## Item 1 — browser_type field resolution

`BrowserFieldResolver` now defines the order used by the page script:

1. a live `#ref` from the last read;
2. the visible label, `aria-label`, `placeholder`, or `name`;
3. one fresh snapshot and a retry when the first pass misses;
4. selector-equivalent `document.querySelector(field)`.

The first pass deliberately does not run the selector fallback. `BrowserSession.type` re-snapshots once, then runs the selector pass. A miss after the whole chain returns the same `browser_target` / "couldn't find that field" error. The password/OTP/card refusal is unchanged in the script.

Files: `BrowserFieldResolver.kt`, `BrowserSession.kt`, `BrowserFieldResolverTest.kt`.

### Honest test limit

The actual DOM resolver runs inside an Android `WebView`; this JVM suite cannot execute the page's JavaScript. The shipped test covers the extracted ordering policy (`BrowserFieldResolverTest`), including that a label starts at Label while a `#ref` starts at Ref and selector is last. Two attempted WebView-level tests were removed because Robolectric's fake page never finishes `loadForInteraction`, which would have tested the fixture rather than the browser. The on-device ref/label behaviour is not proven by this suite; it needs an instrumented/device check.

## Item 2 — sign-in block and handoff removed

- Removed the Google/SSO/checkout identity-surface block from the browser path. `BrowserAuthGuard` now only owns loopback detection; its compatibility `isAuthSurface` seam returns false.
- Removed the reader-fetch handoff (`BrowserHandoff`), all `handoff`/`authNotice` session state, the `browser_handoff` error mapping, the open/status handoff fields, the eval/handoff guards, the sign-in-wall page callback, and the `BrowserScreen` "Continue in your browser" banner with its `onClose` button.
- `AGENTS.md` now records the owner's 2026-12-06 order: Google/SSO sign-in in WebViews is allowed; do not re-add the block or handoff banner.
- RAM caps, loopback preview exemption, download prompts, driving/takeover behaviour, and the `browser_type` sensitive-field refusal were not changed.

Tests: `BrowserAuthGuardTest.signInPagesLoadAsNormalBrowserPages`, `BrowserAuthGuardTest.checkoutAndNormalPagesAlsoLoadNormally`, `BrowserSourceSafetyTest` (asserts the block call is gone), and `ReaderServiceTest` no longer expects a handoff.

## Item 3 — worker tool-output spill

`RunServices` now carries a `storeToolResult` callback. `WorkerRunner` passes it to its `AgentLoop`, and `ChatSupervisorServices`/`ChatViewModel` provide the same app-private `ToolOutputStore` used by the coordinator. Worker results therefore get an `output_id` and are fetchable through `read_tool_output`.

Test: `SubagentSupervisorTest.workerSpillsAnOversizedToolResultAndLeavesAFetchId` runs a real worker loop with a custom oversized tool result, reads the persisted worker transcript, extracts the `output_id`, and verifies the full body through the store. A real `read_file` fixture was not used because `AgentToolExecutor` already halves `read_file` output to the 24 KiB cap; the custom tool exercises the loop spill path that the rider is about.

## Tests run

Full suite after the changes:

```
LC_ALL=C.UTF-8 LANG=C.UTF-8 \
JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true' \
TMPDIR=.gradle/vision-verification/tmp \
RIVET_TEST_TMP=.gradle/vision-verification/tmp \
GRADLE_USER_HOME=.gradle-home2 JAVA_HOME=.jdk17 \
ANDROID_HOME=/home/hatch/android-sdk ANDROID_USER_HOME=.android-home \
/home/hatch/gradle-8.13/bin/gradle --offline --no-daemon --max-workers=1 \
  -I .gradle/vision-verification/runtime.init.gradle -I .init-local-m2.gradle \
  :app:testDebugUnitTest
```

Result from `app/build/test-results/testDebugUnitTest`: **348 test classes, 2,109 tests, 0 failures, 0 errors, 0 skipped**. Gradle: `BUILD SUCCESSFUL in 10m 51s`.

The coordinator prompt baseline shifted because browser tool copy changed; `CoordinatorBudgetTest` pins were updated to 7,893 / 7,879 tokens.

## Honest gaps

- No on-device/instrumented WebView test of the actual `browser_type` DOM chain. The pure ordering seam is covered; the JavaScript execution and real Wikipedia ref are not exercised by the JVM suite.
- No end-to-end OAuth/SSO login was performed. The block and handoff code are removed, and the policy test proves identity URLs are no longer classified as blocked, but the network/WebView flow was not run on a device here.
- The worker spill test uses a custom oversized tool because the normal `read_file` tool already respects the 24 KiB cap. It verifies the loop spill, not a second production tool with a larger payload.
- Spill files remain append-only; this batch did not add cleanup for tool-output storage.
- Parent-commit JiTTest proof was not rerun as separate parent checkouts; the new tests describe the parent behaviour (blocked sign-in, no resolver stages, no worker fetch id) but the evidence above is the full branch suite.

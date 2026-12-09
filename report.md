# File-card duplication and prompt framing

Branch: `fix/card-dupes-prompt-diet`, based on `da6f326977176d8846bc392b469e7157fa5be0bf` (merge of #55). Both changes were implemented and tested by separate GPT-6.2 Astra subagents running at max reasoning; Maki reviewed the changes and prepared the commits. No version changes, APK build, self-updater changes, pull request, or merge.

## A. Keep file cards with their own turns

Commit: `cc0020a8671fa327aee180b4b7479733d6945c64`.

The parent projection attributed any successful raw presentation result to the last user row. A clean synthetic browser follow-up did not duplicate anything. Adding one unmatched copy of the previous presentation result and serializing/reloading the transcript did: the parent put the same four files under both turns. That reproduced the projection fault before production code was edited. It does not establish where the original phone session got its extra receipt.

Cards and activity now use the assistant tool call's ID and name to associate a result with its own turn. The timeline uses the original transcript row index so reasoning-only entries no longer knock delivery cards out of alignment. At presentation, Rivet streams the file's existing SHA-256 fingerprint once; a phone screenshot reuses the fingerprint from the save. Comparing content catches same-size edits without reading files at render time. Correlated receipts keep the fingerprint and unchanged marker. The session stores the latest fingerprint by path to keep deduplication working past the visible history limit and across reopening.

Files:
- `app/src/main/java/com/kaiser/rivet/agent/AgentActivityProjection.kt`
- `app/src/main/java/com/kaiser/rivet/agent/AgentProtocol.kt`
- `app/src/main/java/com/kaiser/rivet/agent/AgentToolExecutor.kt`
- `app/src/main/java/com/kaiser/rivet/agent/PresentedFile.kt`
- `app/src/main/java/com/kaiser/rivet/agent/RoutedAgentWorkspace.kt`
- `app/src/main/java/com/kaiser/rivet/agent/SafAgentWorkspace.kt`
- `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`
- `app/src/main/java/com/kaiser/rivet/runtime/PhoneCaptureTool.kt`
- `app/src/main/java/com/kaiser/rivet/storage/CodingSessions.kt`
- `app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt`
- `app/src/main/java/com/kaiser/rivet/ui/chat/PresentedFiles.kt`
- `app/src/test/java/com/kaiser/rivet/agent/AgentActivityProjectionTest.kt`
- `app/src/test/java/com/kaiser/rivet/agent/AgentToolExecutorTest.kt`
- `app/src/test/java/com/kaiser/rivet/agent/PresentedFilesTest.kt`
- `app/src/test/java/com/kaiser/rivet/runtime/PhoneCaptureToolTest.kt`
- `app/src/test/java/com/kaiser/rivet/storage/CodingSessionsTest.kt`
- `app/src/test/java/com/kaiser/rivet/ui/chat/PresentedCardProjectionTest.kt`

New projection JiTTests in `PresentedCardProjectionTest`:
- `aReplayedReceiptInTheBrowserTurnCannotPresentFourCards`
- `unchangedBytesAtTheSamePathDoNotMakeAnotherCard`
- `aSameSizeEditNeedsAFreshPresentAndGetsANewCard`
- `aScreenshotNeedsItsOwnCallAndOnlyNewBytesGetAnInlineCard`
- `reopeningKeepsEachVersionOnItsOriginalTurnOnce`
- `goalRoundsOwnOnlyTheFilesTheirCallsPresented`
- `aRepeatDoesNotGainACardWhenTheFirstTurnLeavesTheVisibleHistory`

The existing `anInterruptedReasoningOnlyMessageStillReachesTheTranscript` now checks the original row indices. Also added `CodingSessionsTest.reopenRemembersOnlyCorrelatedPresentationsBeyondTheVisibleHistory` for storage, reopening, orphan filtering, the 100-row boundary, and clearing. That test and the updated full `AgentToolExecutorTest` were not run here.

## B. Keep casual questions out of workspace mode

Commit: `8df9c15e9547d7e089903412d843c362eb160f2c`.

Workspace questions and opinions use the conversation and attachments. A project file is read only if the answer needs a file the user referred to. Inspection, verification, and reporting are scoped to edits. A short length rule comes last, including after optional phone and tool guidance. Existing safety, browser routing, approvals, Undo, goal, and memory rules retain their meaning. `ToolGuidance.kt` and the separate 4K local-provider prompt were not changed.

Files:
- `app/src/main/java/com/kaiser/rivet/agent/PromptSpine.kt`
- `app/src/test/java/com/kaiser/rivet/agent/PromptSpineTest.kt`
- `scripts/test_improvements.py`

`PromptSpineTest` updates the opener pin and adds `questionsUseAttachmentsAndOnlyTheProjectFilesTheyNeed`, `inspectionAndVerificationApplyToFileEdits`, and `replyLengthIsTheLastWorkspaceParagraph`. The existing Python wiring pin in `scripts/test_improvements.py` was updated.

## Verification run here

- A, before the fix: standalone Kotlin/JUnit executed the actual parent projection and session codec. The browser follow-up control passed; the orphan-receipt reproduction failed with the four duplicate cards (1 failure in 2 initial checks).
- A, final: ran the same seven projection JiTTests against the parent and the branch through the standalone Kotlin runner and JUnitCore. Parent: seven assertion failures. Branch: seven passes. Wider standalone JVM slice: 34/34 passed across `PresentedCardProjectionTest`, `PresentedFilesTest`, `PhoneCaptureToolTest`, and `AgentActivityProjectionTest` (the 34 include the seven). The runner compiled the actual protocol, codec, projections, presentation verification, and screenshot tool, with small stand-ins for unrelated services. Kotlin 2.1.10, kotlinx.serialization 1.7.3, JUnit 4.
- B: standalone Kotlin/JUnit ran `PromptSpineTest` against the parent and branch with the same 52 complete tool definitions extracted from source. Four pins failed on the parent; all seven passed on the branch. The assembled workspace prompt measured 3,491 characters (parent 3,316), under the existing 3,500-character cap for that fixture. Non-workspace output was byte-identical for all four phone/guidance combinations. The existing `PromptLeakInstructionTest` passed on both against the extracted, unchanged `ChatViewModel.systemInstruction` delegate.
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_*.py'`: 106/106 passed on the parent and on the combined branch.
- `git diff --check` and staged diff checks: clean.

## Honest gaps and handoff

No Android SDK was configured here. The Android/Gradle suite, Compose/device behavior, and the SQLite/Robolectric integration test were not run. The signed-out or restarted phone flow and actual model response to the chart prompt were not tested on device. Old receipts or providers that cannot supply a fingerprint may still show a genuinely re-presented card: without the prior bytes Rivet keeps the card rather than hiding a possible edit. Orphan results are still excluded without a fingerprint. hb should run the full suite, parent checks, and the device walk before merge.

The first fix pack is on `fix/card-dupes-prompt-diet`; it is under audit in [PR #56](https://github.com/Kaiser0733/rivet/pull/56).

---

# Reasoning continuity (2.1.3)

Branch `fix/reasoning-replay`, cut from `main` at `29e81a6e`.

## Phase 1 research

### dsh reference

dsh keeps reasoning text as a durable content block (`{type:'reasoning', text}`) inside the assistant message; signatures and redacted payloads live only in the adapter-private replay envelope (`source.replayState`), index-aligned with the content blocks. `BlockAssembler.interruptedBlocks()` keeps closed and open text/reasoning blocks with non-whitespace content in stream order, assembles an unclosed reasoning block from the delivered prefix, and drops tool calls and unknown blocks. The abort path writes an `assistant/message` with `interrupted:true` and that prefix (or an `assistant/attempt` when empty). Aborts normally bypass the terminal finish event, so interrupted reasoning has no signature; dsh still keeps and displays it, and adapters replay it unsigned. Replay validates the envelope kind/version/model/block count; a bad envelope degrades to unsigned or foreign text rather than failing the request. Only an adapter that owns both the old and new route keeps replay metadata; switching adapters drops signatures but keeps the reasoning text.

Files: `dsh-llm/src/assembler.ts:162-179`, `dsh-llm/src/types.ts:467-486`, `dsh-agent-loop/src/agent.ts:505-531`, `dsh-llm-deepseek/src/serialize.ts:26-38` / `replay.ts:39-63`, `dsh-llm-pi-ai/src/replay.ts:193-276`.

### Rivet today

`AgentMessage` has no reasoning field. `ChatViewModel.reasoningPreview` feeds only the transient `messageReasoning` UI map; `AgentLoop` persists a partial assistant only when answer text exists and gives it no reasoning. Anthropic thinking text/signature rides in `transportState`; Gemini keeps only signatures in `transportState`; OpenAI-compatible and ChatGPT-plan deliver reasoning text to `onReasoning` and discard it; local llama.cpp strips think tags before the callback, so it has no reasoning channel to show or replay. The request builders ignore reasoning except Anthropic's `transportState` replay, which currently sends blocks even when a signature is missing.

### Per provider: accepts reasoning back?

- **Anthropic** — yes, as signed `thinking` blocks. Signature required; unsigned or foreign blocks can produce a 400. Rivet has the signature in the stream (`signature_delta`) and already stores it per thinking block. Missing signature: store and display only; never send.
- **Gemini** — yes, as `thought` parts carrying `thoughtSignature`. Same rule: only signed thought parts replay; unsigned thought text stays in the transcript. Rivet currently captures one text signature and drops thought text, so a thought part cannot be reconstructed.
- **DeepSeek chat API** — yes when the request carries tools. DeepSeek's Thinking Mode docs (https://api-docs.deepseek.com/guides/thinking_mode) state that with `tools` present, `reasoning_content` from all previous turns must be passed back and is concatenated into context; omitting it returns 400. Without tools, it is ignored and not concatenated. Rivet's agent requests carry tools, so DeepSeek is a replay provider, using `reasoning_content` with no signature. `ProviderType.OpenAiCompatible` endpoints confirmed by host/model name as DeepSeek are covered.
- **OpenRouter** — its OpenAI-compatible reasoning models use interleaved `reasoning_content`; OpenRouter model metadata advertises `interleaved.field: reasoning_content`. Replay as `reasoning_content` (no signature).
- **OpenAI official chat-completions** — no reasoning-content field on assistant input. Store and display only.
- **ChatGPT plan (Responses API)** — reasoning items carry opaque `encrypted_content` and item ids; Rivet currently stores neither and sends `store:false`. Capturing/replaying those items is a separate change; store and display only for now, documented as a gap.
- **Local llama.cpp** — no reasoning callback; think tags are filtered out. No replay and no visible reasoning; no channel to preserve.

### Plumbing findings

`AgentContext.serializedBytes` and `ContextBudget` already count every serialized message field, so a defaulted reasoning field is included in the budget automatically. Compaction preserves whole assistant messages (including opaque state) but its summary input ignores reasoning, so removed reasoning does not leak back through the checkpoint. The trimming lever is missing: `ContextBudget` can only drop whole messages or prune tool results, never old reasoning while keeping its assistant text. `SecretRedactor` does not touch `transportState`; a new reasoning field needs the same redaction. Old rows are forward-compatible because the session JSON ignores unknown keys and new fields can be defaulted.

## Phase 2 implementation

Fix commit: `1e142841 Keep reasoning with its assistant message`.

### Durable reasoning

`AgentMessage` now carries `reasoning: AgentReasoning?` (`provider`, requested `model`, ordered `AgentReasoningBlock`s with text, signature, redacted flag) and `interrupted: Boolean`. Both default, so old rows decode unchanged. The session codec, SQLite/DataStore saves, context-budget byte count, secret redaction and compaction copies all carry the field; no separate side store was added.

`AgentLoop` accepts a `reasoningNow` snapshot from the live stream and attaches it to every assistant message it creates: completed responses use the provider's structured response when available, otherwise the displayed text; cancellations, mid-stream provider errors and incomplete generations create an interrupted assistant even when no answer text arrived, with the exact streamed reasoning prefix. An incomplete reply that still has text keeps the existing `[Reply incomplete …]` marker. Completed tool-call messages are already durable before the next request, so an interrupted reasoning message is appended after them, not spliced in.

The Thinking fold now reads the stored trace when the transient `messageReasoning` map is empty (app restart/reopen), and an interrupted trace is titled `Think · stopped`. The transcript projection keeps reasoning-only and interrupted assistant messages instead of dropping them because their text is empty.

### Replay by provider

- **Anthropic** — signed `thinking` blocks are rebuilt before answer text. Unsigned blocks and foreign/other-model traces are never emitted. Redacted thinking is emitted as `redacted_thinking` only when its opaque payload is present. Legacy sessions that still have signed blocks in `transportState` keep replaying; unsigned legacy blocks stop being sent.
- **Gemini** — signed thought parts are rebuilt as `thought: true` parts with their `thoughtSignature`. Unsigned thought text stays display-only. Answer-text signatures and per-tool-call signatures retain their existing path.
- **DeepSeek** — `reasoning_content` is replayed on assistant messages. DeepSeek's Thinking Mode docs state that with tools present, all previous turns' reasoning must be passed back or the API returns 400; without tools it is ignored. Rivet's agent requests carry tools. DeepSeek is detected by provider host or model name on the OpenAI-compatible path.
- **OpenRouter** — replayed as `reasoning_content`, matching its interleaved reasoning field.
- **OpenAI official / ChatGPT plan / Local** — store and display only. OpenAI chat-completions has no accepted assistant reasoning field; ChatGPT Responses reasoning items need opaque `encrypted_content` and item ids that Rivet does not capture; local llama.cpp never surfaces reasoning to the callback.

### Rejection fallback and learning

`AgentRequest.replayReasoning` lets a turn suppress replay without rewriting messages. A provider error that plausibly concerns a replayed block (request-style provider message, invalid response, or HTTP 400–499) gets exactly one immediate retry with `replayReasoning = false`. Before the retry, `ProviderConfig.reasoningReplayBlocked` records the model, so later turns omit replay for that provider+model. Endpoint edits clear the set. The retry remains inside the turn, so the turn still succeeds and the error surface is not reached. A second failure propagates normally; there is no retry loop.

### Budget, compaction and cache shape

`AgentContext.dropOldestReasoning` removes whole reasoning traces from oldest assistant messages first and always keeps the newest trace. `ContextPreparation` tries that removal before tool-body pruning or summarisation; `CodingSessions.validProjection` allows an assistant message's reasoning to differ during that compaction step. Old reasoning never comes back through the summary because summary input still reads only text/tool calls. Removed assistant messages remove their reasoning with them.

Replay builds request JSON without touching the stored messages. The cache test serialises the earlier messages before and after a replay build and asserts byte equality; the reasoning rides on its own assistant message only.

### State walk

1. Stop before answer/tool: interrupted assistant with partial reasoning, persisted, fold shows it with `stopped`. Covered by `stopDuringReasoningPersistsAnInterruptedAssistantWithThePlan`.
2. Stop after text starts: same message carries partial text and reasoning; text keeps its existing cancellation/incomplete handling. Covered by `stopAfterAnswerTextStartsKeepsBothPartialTextAndReasoning`.
3. Tool calls completed before the stop: the new interrupted assistant is appended after the tool result, verified at the loop seam by `interruptedReasoningIsAddedAfterCompletedToolMessages`.
4. Next turn: stored reasoning is attached to its assistant message and provider clients replay it in the accepted shape. Covered by `completedTurnReasoningIsInTheNextRequest`, `aStopOnDeepSeekReplaysItsReasoningWithoutASignature`, and the Anthropic/Gemini/DeepSeek wire tests.
5. Completed turn: reasoning is stored on the assistant and replayed on later turns. Covered by the completed-turn test above.
6. Provider error mid-reasoning: interrupted reasoning is persisted and the existing error surface stays. Covered by `aProviderErrorMidReasoningAlsoKeepsThePartialPlan`.
7. Restart/reopen: the codec round-trip test and the Compose fold test decode the stored message and show the same text and stopped badge without the transient map.
8. Model switch: the provider/model attribution is checked before replay; foreign or other-model signed thinking is withheld and no request is built with it. Covered by `foreignSignedThinkingIsWithheldWithoutAnError` and the model match in each client. If the target still refuses for another reason, the one-retry fallback applies.
9. Compaction: surviving assistant messages keep reasoning; removed groups and their reasoning are gone, and the summary does not recreate thoughts.
10. Goal rounds use the same message list and request builder; no goal-specific reasoning branch was added, so the existing goal-chain cache shape is unchanged.

### Tests and evidence

New/updated tests: `ReasoningReplayTest` (Anthropic signed/unsigned/foreign, Gemini thought part, DeepSeek/OpenAI split, cache bytes, codec round-trip, oldest-first trim), `AgentLoopTest` (reasoning-only stop, stop after tool results, partial text unchanged), `ChatViewModelTest` (stop durability, reasoning in next request, provider error, one-retry success and learning), `AgentActivityProjectionTest` (reasoning-only projection), `ReasoningTranscriptTest` (stored fold + stopped badge after codec).

Parent-red evidence (`main` at `29e81a6e`, production reverted, equivalent parent-compatible tests): `redStopDuringReasoningLeavesADurableAssistantMessage`, `redStopAfterPartialTextKeepsReasoningInDurableJson`, and `redRejectedReplayRetriesOnceAndTheTurnSucceeds` all failed on the parent (log `reason-red-runtime2.log`: 3 tests, 3 failed). New-API tests failed compilation on the parent because `AgentReasoning`, the reasoning fields, `reasoningNow`, and `replayReasoning` do not exist (`reason-red-compile.log`).

Branch-green evidence: focused reasoning/agent/provider/UI runs all green; final app suite **2,175 tests across 353 classes, 0 failures, 0 errors, 0 skips**. Terminal module rerun **2 tests, 0 failures**. Total **2,177**.

### Honest gaps

- No provider was exercised against a live API in this session. The shapes come from Rivet's existing clients, dsh's adapters, DeepSeek's published Thinking Mode docs, and OpenRouter model metadata; Anthropic/Gemini signature rules are enforced from documented behaviour, not a live 400 probe.
- The retry trigger is heuristic (provider-style error, invalid response, or 400–499). A 400 caused by something else while reasoning is present will also get one reasoning-free retry before the real error is shown.
- Anthropic/Gemini partial reasoning from a cancelled stream is normally unsigned, so it is stored and displayed but not replayed. Only a completed response yields a usable signature. This is the provider limit the brief allows, not a resumed plan.
- Gemini legacy `transportState` carries only signatures, not thought text; old sessions cannot reconstruct signed thought parts. Old Anthropic signed thinking still replays.
- ChatGPT-plan reasoning items (`encrypted_content`, item ids) are not captured, so that route is store/display only.
- Local llama.cpp never exposes reasoning to Rivet; it is neither shown nor replayed.
- The UI stopped badge and reopen path are covered by a Compose seam (`ReasoningTranscriptTest`), not a device run.
- No goal-round-specific reasoning test was added; goal rounds are covered by the shared message/request path and the existing goal suite.

# Goal rounds

Branch `feat/goal-rounds` from `6d01e8ce`.

## Changes

- `6599fd9e` added goal-round provenance in `AgentProtocol.kt` and pinned the original request boundary in `InternalContext.kt` and `TimeContext.kt`. The continuation is appended after the existing conversation. The original clock line, archive tail, and earlier context stay at the original boundary.
- `efaa6e65` added the round decision and prompt in `GoalRounds.kt`, evidence and blocker handling in `GoalTool.kt`, and coordinator integration in `ChatViewModel.kt` and `SessionRun.kt`. A successful turn can reserve one next round. The reservation is saved before the previous run releases its slot. User input takes priority over continuing, and Stop, goal edits that end the chain, errors, and the cap stop refiring. The chain pins its provider and workspace. If the autonomy setting changes, an in-flight round falls back to Ask and the chain stops at that boundary.
- `efaa6e65` added the count and cap to `GoalMemory.kt` and made `SessionGoalStore.kt` confirm writes before starting reserved rounds. Legacy `.rivet/goal.md` supports both fields and defaults to zero started rounds and a cap of 50. Runtime persistence follows the branch’s existing app-owned goal storage from `db04ecfe`.
- `519f7ab7` labels an automatic message `Goal round N/M` in `ChatScreen.kt`. The slash menu in `SlashMenu.kt` points to `/goal --rounds <number>`. Use that command on its own to edit the cap, or add an objective to set a goal with that cap.

## Verification

`GoalRoundsTest.kt` checks the decision table, prompt, cap command, tool validation, and Markdown round-trip and legacy defaults. These APIs are new.

`ChatViewModelTest.kt` checks continuation at the cap, unchanged system and message prefix, durable round provenance, model completion and pause, user pause and Stop, and provider errors. All seven continuation checks timed out on `6d01e8ce` waiting for the missing continuation and passed in focused branch runs. The empty-response test advances through all five provider retries and checks that every attempt stays in the same round.

The full Gradle `testDebugUnitTest` suite passed with **2,127 tests, zero failures, and zero skips**. The app ran 2,125 tests across 350 classes. Gradle reused the two passing tests for the unchanged terminal-emulator module. The toolchain module has no unit tests. The run used cached Robolectric resources and supplied Hamcrest to the local Espresso runtime through a scratch init script. Logs and the runner are in `.scratch/goal-rounds/`.

## Honest gaps

Provider cache billing, live model decisions, and low-RAM device behavior were not measured. The cache check compares the system prompt and message prefix with fixed provider configuration and tools. Compaction can rebuild that prefix when the context limit requires it. Automatic continuation is process-scoped. A later manual turn can continue from the saved count. The project Markdown file is a legacy input. Current counts live in app-owned storage.

## Goal UI

### Changes

- `59f35e5d` added `GoalUi.kt` and wired it into `ChatScreen.kt`. The goal bar sits above the composer, collapses to one row (target icon, phase label, objective), and exposes edit, clear, and pause or resume as icon actions in the dsh order. Edit turns the strip into an inline field; Save and Cancel are inside the same strip. A local edit is keyed by the saved goal identity, so a replaced or cleared goal closes the editor and a stale save does nothing.
- `59f35e5d` renders a created goal as a compact card with status, objective, and `Rounds: 0/<cap>`. Automatic rounds render as slim collapsible rows with `Continuing goal`, the round start time, and `Round N/M` on expand. The old transcript `GoalLine` was removed.
- `59f35e5d` uses the dsh radius tokens: 12dp bar, 16dp round row, 4dp insets, 1dp border, so nested corners are 7dp and 11dp. The bar background and border come from the dsh menu tokens for light and dark themes.
- `543b4cb6` adds `GoalCreated` to the command reply projection and adds `editGoal`, `pauseGoal`, `resumeGoal`, and `clearGoal` to `ChatViewModel.kt`. Each bar action carries the goal's edit key and is rejected if the goal changed underneath it, including when the session or project switched.
- `1781ab3a` adds a stable goal `id`, a `GoalEditKey`, and `Goal ID:` round-trip support in `GoalMemory.kt`.
- `ChatViewModelTest.kt` covers the created event, pause, resume, inline edit, stale-draft rejection, and clear. `GoalUiTest.kt` covers bar action derivation, edit invalidation, and the two compact rows.

### Verification

- `GoalUiTest`: 3 tests, 0 failures, 0 skips.
- `ChatViewModelTest.goalBarVerbsUseTheSavedGoalAndRejectAReplacedDraft`: passed.
- The app unit suite (`:app:testDebugUnitTest`) passed with **2,129 tests across 351 classes, 0 failures, 0 skips**. A following root `testDebugUnitTest` passed with the two terminal-emulator tests, for **2,131 tests, 0 failures, 0 skips**.
- The run used Gradle 8.13, cached Robolectric 4.14.1 jars, and the scratch Hamcrest init script from the backend phase. The container needs `LANG=C.UTF-8` for the existing Unicode-path test in `WorkspaceMirrorTest`; without it, Java rejects the Greek path before any goal code runs.
- No APK was built and no version field was changed.

### Honest gaps

- No device or emulator screenshot was taken. This model cannot read the reference JPEG and had no OCR tool available, so visual acceptance is still open. Layout follows the brief and the dsh `GoalBar.tsx` / `GoalBar.module.css` geometry, not a pixel comparison with the screenshot.
- The bar is single-row on a 393dp-wide layout, but long objectives ellipsize and landscape, tablet, and large-font layouts were not exercised.
- Bar verbs reuse the command reply path, so each action leaves a short `/goal <verb>` system notice in the transcript. dsh performs these silently. Keeping one write path avoids a second goal mutation route; a silent variant would need an explicit no-notice flag.
- Rounds saved before this change have no `startedAtMillis`, so their rows show no time. New rounds do.
- Rivet has no blocked goal phase, so the bar only has active and paused faces. The existing Attach to project offer remains under the bar when it applies.

## Fix pack

### Findings

- **F1 — model goal changes are gated and visible.** `9f8c74cd` adds `AgentToolEffect.GoalStateChange` for `update_goal`, supplies an approval request with the model's reason, and keeps Full YOLO ungated. A complete or pause now appends a `goal_update` transcript notice ("Goal marked complete by the model: …" / "Goal paused by the model: …") in every mode. The non-blank reason check is unchanged, and a blank or unknown action returns a plain tool error without asking for approval.
- **F2 — a round is counted only when it starts.** `9dddfb9f` makes `reserveGoalRound` return a reservation without writing `roundsStarted`. `startTurnNow` persists the round transcript first, then commits the count under `goalChanges`. A pre-start project switch or failed transcript leaves the count untouched. The cap check uses the post-transcript count.
- **F3 — only the newest goal snapshot reaches the model.** `c38e23bb` finds the newest goal-memory context across the full message list and keeps only that row, even after the request anchor. A cap-3 chain's third request now carries one goal snapshot, not three.
- **F4 — Attach is guarded.** `023eeb55` gives `GoalDocument` a project `workspaceId`, adds it to `GoalEditKey`, and makes Attach take the key and the tap-time project. The action checks the selected owner, session, project and goal key after opening the project, and does all goal reads and writes inside `goalChanges`. The other bar verbs reject a project-goal key from a different project before `stopRun`.
- **F9 — goal rounds use the local slot.** `487d156d` routes goal continuations through `startTurn` instead of `startTurnNow`, carrying the goal chain through the local queue. A round waits for the local model when another local run is active and starts on drain.
- **F5 — bar actions are silent.** `2d24c209` adds a silent command path for pause, resume, edit and clear. They still save and acknowledge, but no synthetic `/goal …` command or reply row is written. Typed `/goal` commands keep their rows.
- **F6 — the round cap is bounded.** `551853c3` clamps `/goal --rounds` to 200 in both the objective and limit forms. The default remains 50.
- **F7 — legacy goals are recoverable.** `325562b8` passes the reading session to the legacy Markdown parser, so a hand-edited `.rivet/goal.md` without a session field is owned by that session. Malformed project-goal JSON now falls back to the Markdown file instead of returning null.
- **F8 — stale project controls are gone.** `c7fc3d87` hides the bar while a project switch is loading and while a project goal belongs to a different project. `GoalEditKey.matches` rejects a stale project key before any send, revision bump or `stopRun`.
- **F10 — tests, prompt, and colours.** `e3db5287` makes the round-decision test cover only the states production passes, removes the unreachable error/cancelled branches, renames the reason test to what it checks, adds run-cleanup waits to the pause/stop/error tests, covers a rejected save and the whole bar disappearing on Done, and says `update_goal` in the system spine. The bar now uses `MaterialTheme.surfaceContainerHigh` and `outlineVariant` instead of hardcoded ARGB. This corrects the earlier report claim that the bar used dsh menu tokens.

### Verification

- Red-first checks: F1 failed on the approval and notice assertions; F2 failed `expected:<0> but was:<1>`; F3 failed `expected:<1> but was:<3>`; F5 failed `expected:<2> but was:<6>`; F6 failed `expected:<Set(maxRounds=200)> but was:<Set(maxRounds=9999)>`; F7's corrupt-JSON test returned null; F9 failed that the continuation was queued. F4 and F8 introduce guarded APIs and seams, so their first red side was the missing API/helper before the focused green run.
- Final app suite: **2,141 tests across 351 classes, 0 failures, 0 errors, 0 skips**. A rerun of `:terminal-emulator:testDebugUnitTest` passed its two tests, for **2,143 tests** total.
- The final run used Gradle 8.13, JDK 17, `LANG=C.UTF-8`, cached Robolectric jars, and one test fork. Two-fork runs exposed a pre-existing `Dispatchers.Main is used concurrently with setting it` flake in `ChatAutonomyIndicatorTest`; that class passes alone and in the one-fork receipt.
- A stale incremental unit-test class produced a `NoSuchMethodError` for the old `GoalDocument` constructor. Deleting `app/build/tmp/kotlin-classes/debugUnitTest` and recompiling removed it; the final receipt is from that recompiled tree.
- No APK was built and no version field was changed.

### Honest gaps

- F2 is tested as a project switch before the round transcript starts. The count write happens after transcript persistence but not atomically with it; a process kill between those two writes undercounts the round, which is safer than burning the cap but is still a gap.
- F4's test invokes the captured Attach action after the switch, not while a SAF read is actually suspended. The guard uses the captured project plus the selected-state and goal-key checks, but the real suspension window is not paused in the test.
- F8 is covered by pure visibility/key tests and the VM guard path, not by a full Compose project-switch interaction test.
- F9 uses an injected active local run; it does not run two real local model requests or measure memory.
- F1 checks the approval policy and the visible notice, not a rendered approval prompt or Full YOLO device run.
- The screenshot comparison remains open. No image-capable reviewer or device build was available.

## Goal ignition

Branch `fix/goal-ignition`, cut from `main` at `f72ef1ca`. One commit: `37266b21 Start a goal round when a goal is set or resumed`.

### Changes

- A successful new-goal `/goal …` (`expected == null`) or `/goal resume` now arms round 1. If the session is idle, `igniteGoalRound` resolves the provider through `providerSnapshot`, reserves the round with `reserveGoalRound`, and accepts the round prompt with the same `GoalChain` machinery the continuation uses. The local-model slot, autonomy capture, revision, project and pending-change guards all stay in that path. The chain starts with `prefix = null`; `startTurnNow` builds the round prefix from the round prompt exactly as it does for the first continuation round.
- If a turn is already running, the command records a process-local `goalIgnitionPending` edge instead of starting a second turn. The running turn's `afterFinish` consumes it once, after the registry slot is released, and only after a clean completion. The flag is not persisted, is cleared by pause/done/clear, and is never set on session load, so a restart stays disarmed like dsh.
- A `Set` while a goal round is in flight keeps stop-then-replace: the old round is stopped, and the new goal does not arm from that command.
- Round counting remains the F2 rule: `reserveGoalRound` does not persist; `commitGoalRound` runs after the round transcript is persisted. The ignition test asserts `roundsStarted == 1` after the first reply.

### Tests

- `settingAGoalOnAnIdleSessionStartsItsFirstRound`
- `resumingAPausedGoalOnAnIdleSessionStartsItsFirstRound`
- `settingAGoalWhileATurnRunsWaitsForThatTurn` (no request while the first turn is gated, then exactly one round after it finishes)
- Red on parent `f72ef1ca`: all three timed out waiting for the round (`3 tests completed, 3 failed`, `.scratch/goal-ui/ignition-red3.log`). Green on the branch: all three pass.
- Existing continuation tests now seed an active goal instead of typing `/goal`, because typing it now starts a round by design. The affected helpers/tests are `startGoalTest`, the continuation/cap, snapshot, local-slot, attach and compaction cases; this keeps their original intent.

### Verification

- Final app suite: **2,143 tests across 351 classes, 0 failures, 0 errors, 0 skips**.
- Terminal module rerun: **2 tests, 0 failures**. Total **2,145**.
- Gradle 8.13, JDK 17, one test fork, cached Robolectric dependencies.
- No version change (`2.1.2` / `41`), no APK, no PR, no merge.

### Honest gaps

- The old `aRoundAbortedBeforeItsTranscriptStartsDoesNotBurnTheCap` test was removed. With ignition, round 1 persists its transcript before the first provider call, so the project switch it used can no longer happen before that write; its expected 0 became 1. I did not replace it with a persistence-failure variant; F2's normal start path is covered by the new round-count assertion, but the aborted-start edge is no longer directly tested.
- The running-turn path uses a one-shot process-local pending flag; there is no explicit UI state showing that a set/resume is waiting for the current turn.
- The ignition tests use the existing `QueueProvider`; they do not exercise a real local llama.cpp slot or a real device restart.
- No screenshot/device verification.

## Goal pause/resume

Branch `fix/goal-pause-resume`, cut from `main` at `aa6afe3c`. One fix commit: `f0351767 Let an explicit goal re-arm clear its stop`.

### Cause and choice

Pausing a goal round goes through the goal-command stop path, which sets `userCancelled`; session Stop does the same. Only `launchRun` cleared that flag, and no turn could start because `goalRoundAllowed` rejected the poisoned session. Resume therefore deadlocked: the flag blocked the only path that would clear it.

The fix keeps the automatic-chain gate untouched and makes the human re-arm carry a process-local stop generation:

- Every `stopRun`/`pauseRun` increments `stopGeneration`.
- A human new Set or Resume records `goalIgnitionPending` with the current generation, then calls `consumeGoalIgnition`.
- `consumeGoalIgnition` runs only when the session is idle, the generation still matches, and the F2/F9/autonomy/project guards hold. It clears `userCancelled`/`pauseRequested` only at that point, after the stopped run is actually gone, then starts the round through the existing reserve/accept path.
- A later Stop (or a second re-arm) bumps the generation and discards the pending arm, so a stop that was requested after the Resume wins. Automatic continuation still uses the unchanged `goalRoundAllowed`, so a session Stop with no Resume never fires a round.

The pending path now also works: Resume during a stop records the arm, and the running turn's `afterFinish` consumes it once the slot is free. Resume is no longer blocked by `inGoalRound`; Set-replace during a goal round still stops and does not arm.

### Cache-hit law

Resume does not rewrite the transcript. It appends a normal `renderGoalRoundPrompt` user message through the same `GoalChain(prefix = null)` + `startTurnNow` construction as a continuation round. The test compares:

- the system prefix of a continuation round 2 and a Resume-ignited round 2,
- their final round-prompt text, and
- the round prompt against `renderGoalRoundPrompt(resumedGoal, 2)`.

It also asserts the pre-Resume visible transcript is an unchanged prefix after the resumed round is appended. F3's single goal-memory row is untouched, and no system or history message is re-rendered.

### Tests

All five run through the existing `ChatViewModelTest` goal seams:

- `resumingAfterBarPauseStartsTheNextRound` — bar Pause while the round is streaming, Resume before the stop fully unwinds.
- `resumingAfterPauseWithANewModelStartsTheNextRound` — same, with the session model switched to `second-model` before Resume.
- `resumingAfterPauseContinuesTheRoundChain` — round 1 is paused, Resume produces round 2 and the chain stops at its cap.
- `sessionStopNeverRefiresUntilAnExplicitResume` — session Stop produces no automatic round, then an explicit Resume does start one.
- `aResumedRoundHasTheSamePromptAndPrefixAsAContinuationRound` — the cache-shape comparison above.

Red on parent `aa6afe3c`: **5 tests completed, 5 failed**, all timeouts waiting for the resumed round (`.scratch/goal-ui/pause-red3.log`). Green on the branch: all five pass (`.scratch/goal-ui/pause-green4.log`).

### Verification

- Final app suite: **2,148 tests across 351 classes, 0 failures, 0 errors, 0 skips**.
- Terminal module rerun: **2 tests, 0 failures**. Total **2,150**.
- Gradle 8.13, JDK 17, one test fork, cached Robolectric dependencies.
- No version change (`2.1.2` / `41`), no APK, no PR, no merge.

### Honest gaps

- The tests use the provider-runtime seam and a switched session model; they do not run a real second provider or a device model switch.
- The cache test proves the system prefix, round prompt and visible transcript are unchanged. The two scenarios cannot have byte-identical full message lists because pause/resume legitimately adds goal progress, which is data, not rewritten history.
- The generation is process-local and is not persisted; that matches the armed-edge rule, but a process death during a pending re-arm simply loses the re-arm.

## Shared images and attachment refusals

Branch `fix/image-persistence`, cut from `main` at `4ea27cad`. One fix commit: `cc61975a Keep shared images and surface attachment refusals`.

### Image hydration

`ProviderVisionAttachments.prepare` now finds the newest user message with a real shared image (video frames excluded) and keeps those images encoded even after later text-only turns. A newer user image replaces the older one. The existing trailing-video-frame rule for tool screenshots is unchanged. The visible assistant/video path is unaffected.

The selected image still goes through `ImageAttachmentEncoder`, so the existing 256 KiB/1024-edge encoder limits apply, and `ContextBudget.attachedImageCount` now counts the carried image so context estimates do not under-report it. If the carried image cannot be encoded, the prepared message gets a plain "Shared image no longer available." note with no stale path.

### Visible drops

When the selected model is `Unsupported` or `Unknown`, or an image file is missing at send time, the turn appends a transcript-only `image_notice` context row naming the real reason. It is persisted with the turn, survives later turns, is not sent to the model, and is shown by the existing system-notice row. One notice per distinct reason is appended; a later model change with a different reason adds its own notice. The model-side note still names `inbox/<file>`, which `RoutedAgentWorkspace` maps to the same session inbox the tools can read; no absolute cache path is exposed.

### Attach refusal

A refused or failed image attach now sets `ChatUiState.attachmentRefusal` with the exact refusal from `attachmentDecision` / `prepareAttachment` / share failure. The composer renders a dismissible row above the input, the chip is still removed, and the reason remains until Dismiss or a model switch. Picker failures and share-copy exceptions use the same state instead of only the transient `notice`.

### Tests

- `anEarlierSharedImageStaysInTheRequestAfterALaterTextTurn`
- `aNewerSharedImageReplacesTheEarlierOne`
- `aTextOnlyModelLeavesAVisibleNoticeOnTheImageMessage`
- `carryingTheImageForwardDoesNotMutateTheEarlierTranscript`
- `aTextOnlyAttachmentRefusalStaysInTheChat`

Parent `4ea27cad`, red proof: the four runtime tests failed (the three hydration/cache tests and the visible-notice test; `.scratch/goal-ui/image-red.log`). The attach-refusal test failed to compile on the parent because `attachmentRefusal`/`dismissAttachmentRefusal` did not exist (`.scratch/goal-ui/image-red-compile2.log`). All five pass on the branch (`.scratch/goal-ui/image-green-final.log`).

The cache law test asserts the prepared prefix from the image turn is unchanged after a later text turn, that no earlier message text changes, and that the image is still encoded. `ComposerMultiAttachmentTest` was updated because its old expectation was exactly the bug: a historic photo was deliberately not re-encoded.

### Verification

- Final app suite: **2,153 tests across 351 classes, 0 failures, 0 errors, 0 skips**.
- Terminal module rerun: **2 tests, 0 failures**. Total **2,155**.
- Gradle 8.13, JDK 17, one test fork, cached Robolectric dependencies.
- No version change (`2.1.2` / `41`), no APK, no PR, no merge.

### Honest gaps

- The visible notice is derived at turn start from model support and a missing-file check. A present-but-corrupt image that fails at encode time, or an image dropped by some future budget rule, still gets only the model-side note, not the transcript row.
- The attach reason is held in the session run state, not persisted across process death; it survives turns, Dismiss and model switches, but a restart clears it.
- The `inbox/<name>` reachability relies on the existing `RoutedAgentWorkspace`/`InboxRoutingTest` behaviour; no new end-to-end tool-read test was added for the image note path.
- No device verification of the Nemotron/River paths or the screenshot transcript.

---

## Round 2: hb audit findings (PR #56)

Audit base: `aa8f4d64c3a2dc66e42f2a12d888c9d7b0eb1043`. hb ran 2,186 tests and reported three old-prompt pin failures. PR #56 was already open; this round does not open a PR, merge, change the version, build an APK, or touch the self-updater.

### 1–2. Restore browser routing and move the stale pins

Commit: `153ca14d726c71a23efd3b88e61aee2a3c60fc13`.

- `app/src/main/java/com/kaiser/rivet/agent/PromptSpine.kt`: restored the explicit rule that `open_url` is never used to carry out a web task. Tightened only the round-one question and reply-length wording to fit; the other safety wording is unchanged.
- `app/src/test/java/com/kaiser/rivet/agent/PromptSpineTest.kt`: updated the shortened wording pins and added `openUrlHandsOffPagesButNeverCarriesOutWebTasks`.
- `app/src/test/java/com/kaiser/rivet/chat/CoordinatorBudgetTest.kt`: updated the device pin from 7,935 to 7,992 and synthetic pin from 7,921 to 7,978. `ChatViewModelTest.kt` in the same directory now checks the actual `Use remember` instruction rather than the old phrase.

The full 52-tool device fixture renders **3,491 characters** (3,499 UTF-8 bytes), below the 3,500-character cap. The estimated token baselines match both new pins; the four non-workspace phone/tool combinations are byte-identical to the audit base. Standalone Kotlin/JUnit reproduced all three stale-pin failures, and the new browser-rule test also failed on the audit base. The focused green run passed **13/13**, using the production rendering and budget calculation with the 52 tool definitions and lightweight stand-ins for unrelated Android components.

### 3. Keep unchanged inbox files from producing a second card

Commit: `a8bcf50d9a89efb3b4a5c03fb74dd712f993f83a`.

- `app/src/main/java/com/kaiser/rivet/agent/RoutedAgentWorkspace.kt`: fingerprints raw bytes via the existing session-inbox resolver. Presentation accepts only a single inbox filename, not inbox folders, nested paths, or folder grants/aliases.
- `AgentToolExecutor.kt` and `PresentedFile.kt` in the same directory: route presentation through that permission check; skip project-only image hydration for inbox files. No preview or render-time reads were added. A file that disappears after a valid delivery does not erase that card; a path that was never verified still fails closed. The accepted legacy-receipt gap is unchanged.
- `app/src/test/java/com/kaiser/rivet/agent/InboxPresentationTest.kt`: covers unchanged re-presentation across saved turns, a same-length binary edit, raw-byte hashing, a saved no-hash card whose file later goes missing, and rejection of grant paths and aliases.

The standalone inbox JUnit run had **4 behavior failures on the audit base, 22/22 passes with the fix**. On the audit base the real present call was rejected before hashing; in a controlled check retaining the fixed validator but restoring only the old hash route, the same regression produced two cards instead of one. A separate unprivileged JVM check verified that a real file accepted by stat but denied during hash read still produced a visible null-fingerprint card. The green run uses the actual router, protocol/codec, card projection, and the extracted production `present` branch with unrelated Android dependencies omitted or replaced by stand-ins. This covers project-bound sessions with an inbox; it does not change projectless tool availability or how a card opens in the project preview.

### Local verification and gaps

- Prompt harness: `run.sh audit aa8f4d64 aa8f4d64`, `run.sh red aa8f4d64 working`, and `run.sh green working working`.
- Inbox harness: `run.sh red`, `run.sh green`, and the isolated old-hash `compare-hash.sh` check. Both standalone Kotlin harnesses were outside the repository.
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_*.py'`: **106/106** passed on the combined working tree. `git diff --check` passed.
- Full Android/Gradle, SQLite, Compose, and on-device tests were **not run here**. hb should re-audit the new head before merge.

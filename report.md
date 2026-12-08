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

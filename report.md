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

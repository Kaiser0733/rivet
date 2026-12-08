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

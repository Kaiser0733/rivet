# Round 9

Started `fix/round9` at the shipped tree `fb469821`. Merged `origin/feat/system-prompt` at `a383eaf9` in `96a5e702`. The merge had no conflicts.

## System-prompt gate

CI run `46647048335` failed four `ConversationTitleLifecycleTest` cases. The local run of the same production tree reproduced all four. `ChatViewModel.projectContext` adds the runtime snapshot to the durable active history when the facts change. The first turn therefore has one internal event in addition to its user and assistant messages. The CI assertions treated the internal event as part of the visible transcript. The first request, the cleanup follow-up, the successful turn after Stop, and the forbidden/invalid title cases all retained their expected provider calls and user messages.

`b34a8b62` updates those assertions to verify the one persisted runtime snapshot separately from the ordered conversation and the exact event count. The title request still carries no tools, and cancellation and provider failure keep their existing assertions. All 13 title tests passed against the merged production code with the revised contract.

## Fixes

| Item | Change | JiTTest and parent finding |
| --- | --- | --- |
| 15. Large projects | `89224517`, `694c5155`, `20ece63f`, `7fba1632`, `07a6b8cf`, `f1ab670c`. `WorkspaceMirror.kt` and `FingerprintIndex.kt` use durable provider and local fingerprint indexes. Warm probes read metadata and reuse matching hashes. External drift is adopted one path at a time and copied bytes are verified before replacement. `TurnCheckpoint` and `RunCheckpointStore` reuse immutable files by hash. Targeted file-tool posts refresh and record their own paths. A run initializes before the provider call and prepares its first checkpoint when it has a mutation. Checkpoint deadlines now cancel in a structured coroutine, and walks check cancellation. `RivetCheckpoint` times local/SAF snapshots, materialization, turn archive creation and post recording. | `warmMirrorOnlyReadsTheChangedDocumentAsTheTreeGrows` counted 200 SAF file opens for one edit in 100 entries on the parent. It checks two at both 100 and 5,100 after reopening the mirror. `successiveCheckpointsOnlyStoreNewFileContents` found zero reusable file objects on the ZIP parent and checks that one changed file adds one new object with Undo intact. `postCheckpointDoesNotListUntouchedDirectoryTrees` bounds directory queries at a file-tool post. `textTurnNeverStartsRunCheckpointPreparation` covers deferring the run snapshot until a mutation. |
| 16. Foreground commands | `5574707e`, `27c3f080`. `AgentLoop.kt` uses the prepared foreground effect to select the execution deadline. The schemas in `AgentToolExecutor.kt` and `TermuxCommand.kt`, `RuntimeController.kt`, `TermuxBridge.kt`, and `TermuxFileWait.kt` share 120 seconds and accept shorter requests. Termux removes the pending operation response and closes its callback when the wait ends. | `noCallbackAndNoOutputIsATerminalTimeout` got null on the parent. `termuxReturnsATerminalTimeoutAtTheSameCapAsAProjectCommand` exercises the Termux service boundary with a virtual clock and reads both schemas. `foregroundTimeoutStopsTheProcessWithoutHoldingTerminalAdmission` covers the project runner's terminal result and managed process state. |
| 17. Settings autonomy | `b69b2734`, `06ccfdf4`. `SettingsScreen.kt` had the picker inside Memory & compaction. The top-level Autonomy row shows the shared mode and opens the same radio controls and YOLO confirmation. | `SettingsAutonomyTest.settingsShowsAndUpdatesTheModeUsedByChat` exercises the new route, stored mode and chat indicator. New surface. |
| 18. Late worker file | `b2c06a32`. An interrupted worker with a saved write receipt can be reclassified when the scoped file's bytes match. `WorkerSessionStore.kt` checks eligible lost rows, and `ChatViewModel.kt` updates the open recovered chat during a bounded wait. | `recoveredChatUpdatesWhenAVerifiedWorkerWriteBecomesVisible` entered Failed with the file absent. The fixture published the file and verified its bytes. The parent never updated the chat. |
| 19. Transcript | `5a5b6129`, `aaf69b1f`, `3b6f653e`. `SpendAccounting.kt` uses “unknown price.” Approved and declined cards leave a display-only canonical event, with scope for the owning conversation. Automatic compaction reads the saved notice into the current transcript before continuing the request. | `unknownCostUsesTheSameLabelAsWorkerPrices` found “unknown pricing.” The grant-delete JiTTest timed out waiting for “Approved.” The pruning JiTTest found the notice missing while the next provider request was pending. |
| 10. Browser | `b9098e08`. `BrowserSession.kt`’s `verifyReaderPaint` sampled the current renderer after a delay, including while the next page was loading. A single blank-but-populated sample called `loadUrl` and published “Page reloaded to restore the view.” The new check binds to the renderer, URL and navigation token, skips loading pages and asks the renderer to repaint before escalating to view recreation for a persistent stall. | `leavingReaderDuringTheNextLoadDoesNotReloadThePreviousPage` counted one capture during the next page's load on the parent. |
| 12. Coffee | `743cf5aa`, `081f1401`. `HistoryScreen.kt` adds the row beside the drawer shortcuts with a 24-unit cup vector using their 1.65 stroke. `RivetApp.kt` uses the existing in-app browser link route for the Vastraa Labs page. | `sidebarOffersAClickableCoffeeLink` could not find the row on the parent. |
| 14. Manual | `c3bea15f`, `fc022a7b`, `3b6f653e`, `dffeb051`. `SkillDiscovery.kt` registers `app/src/main/resources/rivet-skills/rivet-manual.md` at bundled precedence. The body loads through the existing skill tool. A conversation without a folder gets the skill catalog through the skill tool's guidance, so how-to questions work there too. | `rivetManualIsInTheCatalogAndLoadsOnDemand` found no bundled manual on the parent. `unboundChatCanLoadTheRivetManual` checks the actual provider request and tool response. |

## Local verification

- App JVM suite under local JUnit and Robolectric with the cached Android SDK and dependencies. **2,000 passed, zero failures, zero ignored.** The run includes all 13 conversation title lifecycle tests and the 5,100-file Create/Edit/Run/Undo fixture.
- Terminal emulator JVM suite. **2 passed.** Tooling Python suite. **100 passed.**
- The JiTTests in the table passed on `fix/round9`. The parent runs use the integrated `96a5e702` tree so the system-prompt changes are present on both sides. The autonomy Settings entry is new coverage.

The 5,100-file Create/Edit/Run/Undo fixture initially exceeded its existing 120-second limit. `safSnapshot` took about 14.5 seconds, `materialize` about 14.6 seconds, and `TurnCheckpoint.begin` took about 105 seconds. The host thread dump showed it in `FileDescriptor.sync` on a checkpoint object. `07a6b8cf` changed `CheckpointObjects.kt`, `TurnCheckpoint.kt`, and `RunCheckpointStore.kt` to publish the newly seen hashes in one atomic pack per capture, with one sync. `TurnCheckpointTest.successiveCheckpointsOnlyStoreNewFileContents` checks that editing one of 600 files adds one archived hash and that Undo restores the original bytes. The integrated parent had zero packed objects. The 5,100-file fixture passed in isolation with the packed archive and the same deadline.

`06ccfdf4` publishes finished runs before sealing their Undo data and updates the timeout fixtures to execute a mutation before expecting a lazy checkpoint. `3b6f653e` validates approval notice keys when reading the transcript and selects a fresh unbound conversation in the manual test. `dffeb051` updates the storage-failure fixture, which uses an `AgentSessionPersistence` wrapper. It now verifies that the added durable event is the bundled skill catalog. The grant-delete JiTTest checks the approval notice through the concrete conversation store. `27c3f080` re-pins the Coordinator budget after measuring the updated tool contract. The system prompts stayed at 2,691 and 2,712 bytes, the tool schemas changed from 14,582 to 14,566 bytes, and the pinned estimates moved from 7,405 and 7,419 to 7,399 and 7,413 tokens.

Standalone release-mode D8 and `dexdump` measured `AgentLoop.run` at 16 registers with a class peak of 47. `ChatViewModel.send` uses 9 registers, `startTurnNow` 20, and the turn's largest suspend method uses 200. No APK was built.

### CI cancellation test follow-up

The XML from runs `46722337529` and `46828655259` shows that `AgentLoopTest.cancelledCommandSyncStopsBeforeTheNextModelRequest` failed at `assertSame` on `2b5f2076`. `5574707e` applies the foreground deadline to the fixture even without a `TurnRunContext`. `AgentLoop.executePrepared` calls `withProjectDeadline`, which launches the command on `Dispatchers.IO` and awaits it on `Dispatchers.Default`. Coroutine stack-trace recovery can copy the `CancellationException` at that await boundary. Both CI failures show the same type and message on either side of the identity assertion.

The unchanged test failed locally with `-ea` and passed with `-ea -Dkotlinx.coroutines.stacktrace.recovery=false`. The test now checks the cancellation message, that mirror sync started, and that the provider received exactly one request. Production code is unchanged.

The full `AgentLoopTest` class passed in five consecutive local JVMs with `-ea`, 70 tests per run and zero failures. CI on the follow-up commit is unverified.

## Honest gaps

- Gradle configured the lint task and completed resource processing. The local lint run timed out while compiling the app's Kotlin sources, so there is no lint result. The full JVM result came from the local JUnit and Robolectric runner.
- Android's SAF API does not expose a universal directory generation or precise change journal. Broad preparation still lists metadata, and a missing size or modification time requires a content read. Android 8.0 also reads local content because its `StructStat` lacks nanosecond timestamps. Cold materialization and a legacy workspace without stamps need a one-time index fill. Archive objects reuse bytes across turns after that fill. The tester's 5,100-file project and its first use after the upgrade need device timing. Capture the phase log below while creating, patching, running and undoing a file.
- The runtime excludes `.rivet-termux` scratch directories from project drift and checkpoints. `.rivet` still carries project skills and memory, and the existing checkpoints skip Rivet's run journals and generated goal progress as before.
- The Termux service owns its process. Rivet ends the wait and releases the callback. A hard stop would require an explicit service-side protocol. On the phone compare the terminal tool result, the phase duration and the Termux process table.
- The late-write test stages delayed SAF publication with a persisted receipt. It does not establish that the original tester's worker created a file. An interrupted worker without a successful in-scope receipt and matching bytes keeps its existing failure status.
- The browser fixture covers a restore overlapping the next navigation. The exact timing of the reported second Wikipedia article and the device's compositor after a redraw need device capture. The Coffee destination and Settings layout also need a phone check.

```sh
adb logcat -v threadtime -s RivetCheckpoint:D RivetRun:D BrowserPaint:V BrowserHost:V RivetTermux:D AndroidRuntime:E > round9-device.log
```

# System-prompt upgrade

Branch: `feat/system-prompt`, base `fb469821` (`batch/surface-fix`).
No merge, PR, version bump or self-updater change.

## Commits

| Commit | Change |
|---|---|
| `13100998` | Per-tool cross-call guidance (`ToolGuidance`, `AgentToolDefinition.guidance`) on the tools that need it. |
| `23af784f` | Stable prompt spine, superseding runtime snapshot, per-turn time line, worker/coordinator wiring. |
| `5630ff20` | Wider project-instruction ranking (global, root → touched, AGENTS/CLAUDE, local variants, dedup), skills framing. |
| `c47e08d0` | Tests updated and added for the new prompt behavior. |
| `1818f91a` | Explicit user-global/descendant instruction framing; concise line in the no-workspace spine. |

## What changed

### 1. Stable spine — `PromptSpine.kt` (`23af784f`)

The API `system` field is now a thin, stable spine. It contains only:

- identity with the selected model (`You are Rivet's coding agent, running on <model>.`);
- inspect/verify/concise-reply rules;
- untrusted-data rule and the AGENTS/instruction precedence line;
- Undo limits (3 checkpoints, 500 MB, 50,000 items) and `.rivetignore`;
- `.rivet-test/`, tool-result sanity, blocked-action recovery;
- `/goal` and `remember`;
- the leak rule;
- the phone-access block when phone tools are exposed;
- tool paragraphs, rendered once each from the visible tool definitions.

Volatile facts are not in this text: no project name, grant list, approval mode, subagent availability, terminal state, browser state, toolchain availability or clock.

### 2. Runtime snapshot — `RuntimeSnapshot.kt`, `InternalContext.kt` (`23af784f`)

A user-role `InternalContext` snapshot (`kind = runtime_snapshot`) carries:

- current project;
- granted folders;
- approval mode sentence (Ask / Basic YOLO / Full YOLO);
- file policy (bound or unbound);
- subagent availability.

Project guidance carries an explicit framing line: user-global guidance first, then root → touched folders, with more specific files refining broader ones below Rivet policy and the current user request.

The first snapshot opens `The following describes your current session:`. A later one opens `This replaces earlier versions of this context, including anything kept in summaries.`. It is emitted only when the project, grants, approval mode or subagent availability changes. It is persisted with the turn, retained through compaction, and re-emitted after the summary by `ProjectContext.projection`; `modelMessages` keeps only the newest and places it before the current user turn. `LocalPrompt.wire()` is unchanged.

### 3. Time line — `TimeContext.kt` (`23af784f`)

`Current time: yyyy-MM-dd HH:mm z (<zone id>).` is a separate per-turn user message inserted before the current user message. It is not persisted and is not part of the snapshot. Coordinator and worker paths both use it.

### 4. Instruction ranking — `ProjectInstructions.kt` (`5630ff20`)

Load order is now:

1. user-global `filesDir/AGENTS.md` (labelled `user/AGENTS.md`);
2. project root, then touched directories, shallow to deep;
3. at each directory: `AGENTS.md`, `CLAUDE.md`, `AGENTS.local.md`, `CLAUDE.local.md`.

More specific files come later. Identical content is loaded once. The existing per-file/total byte budgets, file cap, omission notices and project-context refresh behavior are kept.

### 5. Per-tool paragraphs — `ToolGuidance.kt` and tool definitions (`13100998`)

Cross-call guidance now lives on the tool definition and appears in the system prompt only while that tool is visible:

- exit-code check on `run_command` and the Termux command tool (deduped when both are present);
- background-process tracking on `spawn_process`;
- read-before-overwrite on `read_file`;
- deliverable rule and image rules on `present`/`read_image`;
- archive-evidence rule on `search_archive`;
- untrusted-web rule on `browser_open`.

`run_command`'s description no longer carries the exit-code rule. The guidance is rendered by `PromptSpine` for the coordinator and appended by `WorkerRunner` for workers.

### 6. Skills (`5630ff20`)

The catalog framing now ends with `summaries only; load a skill before acting on it.`

### 7. Worker and unbound parity (`23af784f`)

`WorkerRunner` uses the same spine, tool paragraphs and time line, and appends the existing terminal/browser observation through `TurnContext`. The unbound coordinator spine says project files, terminal and Git are unavailable and omits project/Undo facts. The phone block is kept in the spine for cloud chats and omitted for local models, same as before.

## Token economy

Measured with the exact final code. Counts are Unicode characters (`String.length`), not model tokens.

| Item | Before | After |
|---|---:|---:|
| Assembled spine + tool paragraphs (workspace, phone, 50 tools, model `deepseek-ai/DeepSeek-V4.1-Flash`) | 2,663 | **2,708** |
| Runtime snapshot, first (project `bigproj`, one grant `grants/ab12/Documents`, Ask, subagents on) | 0 (feature absent) | **376** |
| Runtime snapshot, replacement (same facts, YOLO) | 0 | **416** |
| Per-turn time line (fixed sample) | 0 | **50** |

The previous producer also appended `\nGranted folders: <list>` outside `systemInstruction` (39 chars for the sample grant). The new snapshot replaces that ad-hoc line with the project, approval, file-policy and subagent facts.

The 2,708-char spine is inside the owner's 2,700–3,500 working range and below the 3,000 target; it is 46 chars under the dsh reference (2,754). Because it is under 3,500, no line-by-line over-budget justification is required. The per-turn snapshot and time line are deliberately outside this number. Representative total added to the request versus the old grant line is `2,708 + 416 + 50 - 2,702 ≈ 472` chars, but snapshot length varies with project/grant names and approval mode.

## Tests

Commands actually run, with real outcomes:

- `:app:compileDebugKotlin` — **BUILD SUCCESSFUL** (Gradle 8.13, offline, `--init-script .init-local-m2.gradle`).
- `:app:compileDebugUnitTestKotlin` — **BUILD SUCCESSFUL**.
- Final polish (`1818f91a`) re-ran the prompt suite and `ChatViewModelTest`:
  - prompt suite — **41 tests, 0 failures**;
  - `ChatViewModelTest` — **105 tests, 0 failures**.
- Prompt/agent suite via JUnitCore on the compiled debug test classes: `PromptSpineTest`, `RuntimeSnapshotTest`, `TimeContextTest`, `ProjectInstructionsTest`, `SkillContextTest`, `PromptLeakInstructionTest`, `WorkspaceLimitInstructionTest`, `PhonePromptTest`, `LocalPromptBudgetTest`, `CoordinatorBudgetTest` — **41 tests, 0 failures**.
- `ChatViewModelTest` — **105 tests, 0 failures**.
- Mixed affected-area run (the above plus `InternalContextTest`, `AgentContextTest`, `ArchiveRecallTest`, `ContextBudgetTest`, `SkillToolTest`, `BrowserToolsTest`, `SubagentContextTest`, `SubagentToolsTest`) — **225 tests run; 195 passed, 30 failed**. All 30 failures are `AgentToolExecutorTest` setup failures with `NoSuchMethodError` for an `AgentToolExecutor` constructor overload; this work does not change that constructor, and the same class could not be made green in this environment. I am not counting those 30 as passes.

New tests cover: model name in the spine and absence of volatile facts; tool paragraphs present only with their tools; exact spine/snapshot character counts; first vs replacement snapshot wording; no refresh when facts are unchanged; newest-only snapshot on the wire; snapshot retained after the summary; time line format and insertion point; global/root/local instruction order and content dedup; skill framing.

`CoordinatorBudgetTest` baselines were updated to the new measured values: device model 7,419 tokens (was 7,416), synthetic model 7,405 (was 7,409). `LocalPromptBudgetTest` still fits 8K and 16K windows with the new identity line.

## Honest gaps

- **Gradle unit-test task could not run offline.** `:app:testDebugUnitTest` fails dependency resolution for test-only artifacts that are not fully cached (`test-parameter-injector` parent, `error_prone_parent`, `nativeruntime-dist-compat`, `espresso-core`). I used JUnitCore against the successfully compiled debug/debugUnitTest classes instead. This is not the same as a Gradle test-task run; CI remains the final gate.
- **No complete all-class JUnit summary.** A 333-class manual run hung without producing a JUnit summary and was stopped. The counts above are from the named classes, not the whole repository suite.
- **30 `AgentToolExecutorTest` failures** are an environment/classpath constructor mismatch, not a verified regression. They are listed rather than hidden.
- **JiTTest red-on-parent was not executed.** The new tests reference types and signatures that do not exist on `fb469821` (`PromptSpine`, `RuntimeSnapshot`, `TimeContext`, `AgentToolDefinition.guidance`, the new `systemInstruction` parameter list), so they fail at compile time on the parent rather than as an assertion. I did not build a separate parent worktree to capture that compile failure. The behavior tests are green on the branch.
- **No device/emulator/CI run**, no PR, no merge. UI behavior was not exercised; the snapshot is an internal context row and the existing UI filtering was not changed.
- The global `AGENTS.md` path is app-private (`filesDir/AGENTS.md`); there is no settings screen for it, per the brief.
- Snapshot character counts are for the stated sample facts. Real project names, grant paths and mode change the count; no fixed budget is asserted for the snapshot beyond the pinned sample.

## Files

Main: `PromptSpine.kt`, `RuntimeSnapshot.kt`, `TimeContext.kt`, `TurnContext.kt`, `ToolGuidance.kt`, `AgentProtocol.kt`, `InternalContext.kt`, `ProjectInstructions.kt`, `SkillContext.kt`, `AgentToolExecutor.kt`, `ArchiveRecall.kt`, `BrowserTools.kt`, `TermuxBridge.kt`, `ChatViewModel.kt`, `ChatSupervisorServices.kt`, `WorkerRunner.kt`.

Tests: `PromptSpineTest.kt`, `RuntimeSnapshotTest.kt`, `TimeContextTest.kt`, `ProjectInstructionsTest.kt`, `SkillContextTest.kt`, `ChatViewModelTest.kt`, `CoordinatorBudgetTest.kt`, `LocalPromptBudgetTest.kt`, `PhonePromptTest.kt`, `PromptLeakInstructionTest.kt`, `WorkspaceLimitInstructionTest.kt`.

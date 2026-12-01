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

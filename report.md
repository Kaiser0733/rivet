# Rivet Round 13

Branch `fix/round13` from `3c167ffc`. The root-cause trace and plan were committed first as `c501d74d`. [Plan](fixround13_plan.md)

## What stopped the runner

On `3c167ffc`, `RuntimeController.kt:165–171` gave a missing worktree to the shared Round 12 preparation task. A worktree already present at `current/worktree` bypassed that task and went through the 45-second inner deadline in `runForeground` at lines 201–226. That deadline covered `shellWorktree`, including validation of the installed mirror against SAF and the existing pending-change reconciliation. Expiry returned `project_timeout`, `sync: not_started` and the requested root cwd of `""`. That return preceded toolchain setup, process registration and `runShell`. `AgentToolExecutor.kt:909–910` preserves the pre-start receipt fields. `AgentLoop.kt:565–573` publishes the tool-start event before calling the runtime and uses `command_timeout` for the outer foreground deadline.

## Why reopening repeated the failure

`WorkspaceMirror.kt:141–158` and `:600–606` read the installed baseline, local fingerprints, pending-create or recovery state and the external SAF fingerprint index. Direct file tools skip that mirror. `FingerprintIndex.kt:25–43` treats an absent or malformed `saf-fingerprints.json` as an empty cache. SAF entries without usable metadata require a content read as well. The `WorkspaceMirror.safSnapshot` catch at lines 755–757 saved progress only for staged materialization, so a timed-out warm scan kept its old index. The runtime locks themselves are in memory. An unreadable baseline and a dirty interrupted installation have separate errors, `baseline_invalid` and `previous_dirty`.

I reproduced the receipt on the parent with an installed 5,100-file mirror, a truncated SAF fingerprint index and 10 ms per provider open. It timed out at 45.193 s after 4,181 opens. Reconstructing the runtime over the same disk timed out at 45.002 s after 4,262 opens, including all 4,181 from the first attempt. Both returned an empty cwd and `sync: not_started` with zero process starts.

## Why the Round 12 proof missed it

The Round 12 fixture began without an installed worktree. It waited on the shared cold task and used its ready worktree directly. It never launched against a retained mirror whose warm validation needed to read thousands of SAF documents again.

## Fix

`RuntimeController` uses the project-owned readiness task for installed and missing worktrees. It reserves the task under the project lock, performs validation under the mirror lock, and gives the command its deadline after validation and pending-change settlement. A later waiter can join an in-progress validation. Command admission is checked again at launch and the process keeps its requested limit.

`WorkspaceMirror` retains completed fingerprints if a warm scan is interrupted and rebuilds unreadable fingerprint metadata from SAF. The installed baseline and prior worktree are kept. A foreground command with no local edits returns `no_changes` without immediately repeating SAF validation on exit. The next startup still reconciles external changes. Commits `c364bb39` and `af961e30`.

## Verification

| JiTTest | Parent `3c167ffc` | `fix/round13` |
| --- | --- | --- |
| `WorkspaceMirrorTest.retainedLargeCommandRebuildsUnreadableSafIndexAndRuns` | The installed 5,100-file fixture returned `project_timeout` before the fake process started | One start, exit zero, `no_changes`, actual external edit visible to the process. 5,100 distinct opens and at most 5,103 total |
| `WorkspaceMirrorTest.interruptedWarmValidationPersistsCompletedFingerprints` | A fresh mirror reopened all 12 files after interruption. Six had already been read | The fresh mirror read only the six remaining files |

The large fixture also changes one source file without changing its size and gives 5,000 files unavailable modification stamps. Its assertions require the command to rebuild the usable portion of the fingerprint index. `WorkspaceMirrorTest.terminalWriteThenCommandSyncsBeforeTheCommandStarts` still passes. The full local Kotlin/JUnit run passed all 2,028 tests, with zero failures and zero ignored. It compiled the changed app sources and the full test suite using the cached Android dependencies and Robolectric runner. The Python checks passed all 105 tests.

## Device evidence still open

- The handset connection was unavailable from the host. The report identifies the startup receipt. The exact retained cache bytes, stamps and phase timing on the phone remain unobserved.
- The host fixture uses the real mirror and runtime startup with a fake process and a delayed SAF provider. The owner still needs to run `ls` and a foreground command on the retained big project install.
- Providers that omit modification stamps can still require content validation on subsequent starts.

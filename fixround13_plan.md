# Round 13 plan

Base `3c167ffc`. Scope is improvement item 33.

## Root cause

The receipt identifies the pre-process warm path. In `RuntimeController.kt:165–171`, a directory at `current/worktree` bypasses Round 12's shared preparation. `runForeground` then calls `shellWorktree` under the 45-second inner deadline at lines 201–226. A deadline there returns a `RuntimeCommandResult` with `project_timeout`, `sync: not_started` and the requested cwd, which is empty for the project root. It returns before toolchain setup, cwd resolution, launch registration and `runShell`. `AgentToolExecutor.commandResult` serializes those fields. The outer foreground timeout reports `command_timeout`, and the earlier checkpoint timeout produces a generic stopped tool result. The chat row starts at `AgentLoop.kt:565–567` before the executor calls the runtime. Its running label can therefore appear while no subprocess exists.

Warm startup enters `WorkspaceMirror.prepareLocked` at lines 141–158. It reads the installed baseline and local fingerprint state, then validates the external SAF tree. For a clean local mirror this is `refreshExternalChanges` at lines 600–606. A dirty one first follows the existing pending-sync path in `shellWorktree`. Both paths can enter `safSnapshot`. A missing or unreadable `saf-fingerprints.json` is an empty cache, and an entry without a usable size and modification time is also a cache miss. Misses open the actual SAF content. The completed-fingerprint write on interruption at lines 755–757 only runs while copying a staged worktree. A warm validation that times out keeps its old fingerprint index. The next attempt then repeats the same content work. Direct file tools use the selected SAF paths and bypass this mirror state.

The persisted state is an installed worktree with a cold external fingerprint index. In a host probe I first installed a 5,100-file mirror, then left a truncated fingerprint index and applied 10 ms of provider latency per content open. The first call returned the device's receipt fields at 45.193 s with 4,181 source opens and zero process starts. A fresh runtime with the same on-disk state returned the same receipt at 45.002 s with 4,262 opens, of which 4,181 repeated the first pass. This reproduces persistence across reopening. The runtime and mirror locks are in memory. An unreadable baseline has the distinct `baseline_invalid` failure, and dirty interrupted installation recovery can report `previous_dirty`. Neither explains this receipt without evidence of a slow read before the failure. The device connection was unavailable to the host. Its exact cache bytes, provider stamps and phase durations remain unobserved. The 68–73 s figures are whole turns, not measurements of the 45-second inner wait.

Round 12's test started without `current/worktree`. It waited for the separate cold task, passed that prepared worktree straight to the runner and never entered the bounded warm validation on a subsequent launch.

## Change

Reuse the project-owned readiness task in `RuntimeController` for installed and missing worktrees. Reserve it under the project lock and do validation under the mirror lock, outside the foreground process deadline. Other shell admission paths can join the same validation. Keep pending-change settlement and command admission ordering. Start the execution deadline after a validated worktree is available. Keep the process timeout.

In `WorkspaceMirror`, save completed warm fingerprints when validation is cancelled, as for staged copying. Retain the installed baseline and existing workspace data. A foreground command with no local changes can report `no_changes` at completion. Its next startup still validates external changes. This avoids immediately repeating a full SAF scan when the provider cannot supply stamps.

## JiTTests

`WorkspaceMirrorTest.retainedLargeCommandRebuildsUnreadableSafIndexAndRuns` starts from an installed worktree with truncated fingerprint metadata, real retained baseline files and a 5,100-document provider with 10 ms per open. Most documents have unavailable modification stamps. The command must see a same-size external content change, start once, return its output and rebuild the index for cacheable files. Count reads to catch either clearing the worktree or repeating validation after a no-change command.

`WorkspaceMirrorTest.interruptedWarmValidationPersistsCompletedFingerprints` stops a warm scan and opens a fresh mirror on the same storage. It must reuse the fingerprints it completed before cancellation. Keep the existing cold-copy and pending-change tests.

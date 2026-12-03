# Rivet Round 11

Branch `fix/round11`, base `93225e8c`. [The plan](fixround11_plan.md) was committed first as `dfab08e3`.

## 26. Large project mutations

Round 10 shared the checkpoint manifest after mirror preparation. The cold `WorkspaceMirror.prepareCheckpoint` path still opened and copied the entire SAF tree before either checkpoint started. The device reported 136–278 second turns on the 5,100-file project.

`RunCheckpointGate`, `RuntimeController`, `SafCheckpoint`, `TurnCheckpoint` and `RunCheckpointStore` use the tool's affected SAF paths for before and after records. A create records absence and existing parents with metadata. A file edit or delete captures its pre-image. A directory move or delete captures its affected subtree. Restore compares the recorded post state to the live paths and leaves unrelated files alone. The existing readers still handle full-tree snapshots.

Foreground commands prepare their worktree on a separate deadline. `WorkspaceMirror` retains completed, fingerprinted SAF copies if materialization is interrupted. Its sync callback records the affected paths before publishing command changes back to SAF. A cold shell still has to prepare the worktree. A timed-out preparation reports `mirror_preparing` so the next attempt can reuse completed copies. Commits `303d4f2f`, `989275e8`, `7b327b01`, `103c4e88` and `1d62d463`.

## 27. Undo registration

The old gate swallowed an admission error and let the mutation proceed. The agent loop also treated `checkpoint_unavailable` as permission to proceed. Both paths now stop the protected tool before its body runs when Rivet cannot prepare Undo. Ordinary tool results still describe the mutation's actual outcome.

The turn seal uses the saved SAF post manifest outside the run archive lock. Run archive publication reads the turn's pre-images separately. Scope checks respect the existing checkpoint ignore patterns. Only the paths affected by the current mutation are rechecked against its preceding post state. The delete receipt offers Undo when the admitted path has a captured pre-turn image. A scoped run has one cumulative restore point. Automatic tenth-edit and subagent boundaries no longer take separate snapshots during that run. Existing run snapshots remain restorable. Commits `303d4f2f`, `989275e8`, `103c4e88`, `1d62d463` and `b8827513`.

## 28. Browser Back

`BrowserSession.back` used native WebView history and a separate saved cursor. The saved-cursor fallback called `loadUrl`, and WebView could then offer that load as another native Back entry. A redirect during replay could also append to the saved cursor. The tab's saved cursor now drives Back and Forward. Replay updates the selected slot, and at the root `BrowserScreen` closes the overlay through its existing callback. Commits `1fc39cd7` and `ae6c165a`.

## 29. Active tab per project

`BrowserSnapshotStore` saves the active window ID alongside tab snapshots. `BrowserSession` saves the active URL and title synchronously before a switch and restores the active tab and its current URL on return. Late DOM and screenshot callbacks are scoped to the originating store. Commit `122561ae`.

## 30. Approval details

`ChatScreen.ApprovalCard` gives long details a larger scroll viewport and shows a button to reach the remaining text when it overflows. The decision buttons stay outside that scroll region. Commit `9258e172`.

## Verification

| Item | JiTTest | Result on `93225e8c` | Result on `fix/round11` |
| --- | --- | --- | --- |
| 26 | `WorkspaceMirrorTest.firstCreateWithARunDoesNotReadUntouchedSafDocuments` | The first admission opened all 5,100 documents with a 5 ms delay per open | Zero content opens at the first admission and zero additional opens at the second. Both files were created and Undo succeeded |
| 26 | `WorkspaceMirrorTest.interruptedColdMirrorReusesCompletedSafCopies` | Retry reopened 12 documents | Retry read the six remaining documents and reused the six completed copies |
| 27 | `RunCheckpointGateTest.aTurnCheckpointErrorBlocksBeforeTakingTheMutationLease` | Gate returned success after the injected checkpoint error | Gate returned `checkpoint_unavailable` and released the lease |
| 27 | `AgentLoopTest.undoUnavailableBlocksYoloMutation`, `checkpointFailureBlocksApprovedMutationWithCorrelatedResult` | Both executed the tool once after checkpoint admission failed | Zero executions. The model received the checkpoint failure |
| 27 | `WorkspaceMirrorTest.turnUndoDoesNotWaitForTheRunArchiveAndRestoreKeepsUnrelatedFiles` | Turn seal failed to finish while the run archive lock was held | Turn sealed while the lock was held. Restore put back the zero-byte file, removed the created file and preserved the unrelated file |
| 28 | `BrowserProjectScopeTest.redirectedHistoryReplayCannotAddANewBackEntry` | Second Back returned search results again instead of the redirected home entry | Back reached the redirected root and returned `browser_no_back` on the next press |
| 29 | `BrowserProjectScopeTest.switchingProjectsAndRestartingRestoresTheActiveTabAndPage` | Restored active ID was null | The same tab and exact URL returned after the switch and after reconstructing the session |
| 30 | `ApprovalDialogStopTest.longDeleteDetailsCanBeReadWithoutMovingTheDecisionButtons` | The scroll action was absent | The action reached the end of the details with Delete and Cancel available |

The final local Kotlin/JUnit run passed all 2,025 tests with zero ignored. It used the cached Android dependencies and Robolectric runner. The first full run completed 2,026 tests with six failures. The rerun resolved the ignore-policy regression, kept the extra preparation allowance on the real shell path and rewrote the assertions that expected writes after a checkpoint failure. A duplicate new admission test was removed in favor of the existing approval and YOLO tests. The final Python run passed all 105 tests.

## Verification limits

- The SAF harness can measure opens and model a per-open cost. The phone still needs the 5,100-file create, patch, shell and Undo checks on real SAF storage.
- The device report supplies no exception for the small-project Undo failure. The checkpoint admission failure and run-lock stall are reproduced independently.
- Browser tests use a simulated renderer and saved snapshots. The real Google redirect path and Android Back from the browser still need handset confirmation.

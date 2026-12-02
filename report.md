# Rivet Round 10

Base `89d64ac1`. Branch `fix/round10`. [The plan](fixround10_plan.md) was committed as `93495362` before production edits.

## 1. Checkpoint work before the first mutation

`RunCheckpointGate.beforeMutation` used to start a deferred run checkpoint and then a turn checkpoint. Both paths ran a mirror prepare and a full archive scan under the same 120-second deadline. The earlier large-project test used a null run ID and skipped the run half. The new 5,100-file test reproduced two SAF directory queries on the parent where one is sufficient.

`WorkspaceMirror`, `RuntimeController`, `RunCheckpointGate`, `TurnCheckpoint`, `RunCheckpointStore` and `CheckpointObjects` now pass one reconciled manifest into the two checkpoint stores. The stores share immutable archive packs through hard links. Each store retains its own references and can prune its own links. Warm prepares compare local stamps and SAF listings, then read and archive changed content. The first cold prepare still has to read the project. Successful shell sync also supplies a certified post manifest, so command post-recording can reuse the sync result. The shared capture contains the exact pre-run entries. Publishing the run record and its hard links uses app storage in a background job outside the mutation deadline and the project lock. Run finalization waits for publication before exposing Restore.

Commits `8372ae8e`, `687e4c64`, `5f280693` and `77eb8d6b`. `58f94a69` routes the existing fault-injection fixtures through the combined entry point so they still exercise setup failure and cancellation.

## 2. Approval messages

`ChatViewModel`, `CodingSessions`, `InternalContext` and `CompactionNotice` stop recording approval decisions as transcript events and hide old saved decisions from the transcript. Approval and denial still reach the waiting tool. The tool result retains the correlated call ID. Commit `da28bab5`.

## 3. Undo after creating a file

After the touched-file post pass succeeded, `RuntimeController.finishCheckpoint` reopened the project and `TurnCheckpoint.finish` repeated the scan. A provider failure during that second read discarded the Undo row even though the file had been saved and the post manifest was recorded. The recorded post manifest now seals the turn. Undo still compares it against the current live project before changing files. The nested-create test checks that Undo removes the new file and its new directory while preserving the existing file. Commits `606c569f`, `687e4c64`, `f0d7a1bd`, `8855c76d` and `02c10343`.

## 4. Browser start page and address search

`BrowserSession` could restore `about:blank` as a navigation target and send it through a policy that requires a host. The blank tab now stays a browser state across tab creation, selection and reopening. `BrowserScreen` has an error-only Dismiss action and a Google action on the start page. `BrowserUrlPolicy` classifies address-bar input and encodes search terms in the Google `q` parameter. Direct URLs still follow the existing navigation policy. Commits `f16dda7b` and `bed7ed12`. The copy and source pins were updated in `scripts/test_soul_surfaces.py` and `BrowserSourceSafetyTest` in `b4457b78` and `01522b17`.

## 5. Shell write results

On the parent, the regression fixture replaced a 9 MiB file in the shell mirror, exited zero and left the SAF original byte-identical. The tool returned `exit_code:0`, `sync:"failed"`, and the failed path with `AgentToolResult.error == false`. A separate fixture reproduced success status for a nonzero process exit. The device's original tool receipt is unavailable, so the fixture establishes the code path and its misleading result.

`WorkspaceMirror` now applies the existing 8 MiB replacement protection before publishing a shell replacement. `RuntimeController` and `AgentToolExecutor` carry a refused or unsynchronized write as a tool failure with its reason and path. A shell exit status remains available separately. `CommandToolTest.largeOrMalformedOutputKeepsExitStatusInsideResultBound` now requires an error flag while keeping the result-size and exit-status assertions. Commits `afa7595d` and `cf238a45`.

## 6. Android Back inside the browser

The app-level Back handler closed the overlay directly. The browser-level handler covered its menu alone. `BrowserScreen` now handles Back while visible, closes the menu first, and delegates to `BrowserSession` for live or saved web history. At the start of history Back closes the overlay without starting a renderer. Saved navigation back to the start page restores the blank state. Commits `639fb3ad` and `bed7ed12`. In `1fe06252`, the reader close test attaches its fake WebView after opening the new tab, matching the browser lifecycle after a blank tab discards the old renderer.

## Verification

| Item | JiTTest | Parent `89d64ac1` | Branch |
| --- | --- | --- | --- |
| 1 | `WorkspaceMirrorTest.firstRunMutationUsesOneMirrorWalkAndOneArchive` | Two SAF queries on the first mutation, expected one | One query with a real run ID. One shared archive pack. Zero SAF content reads on the next begin and one new archived object |
| 1 | `RunCheckpointGateTest.stalledDeferredRunRecordDoesNotSpendTheTurnDeadline` | Deferred run preparation prevented the tool from starting inside the test budget | Passed |
| 2 | `ChatViewModelTest.successfulGrantDeleteShowsUndoWithoutReopeningTheChat` | Approval decision appeared in the transcript | Passed in the JVM suite. The decision stayed out of the live and persisted transcript |
| 3 | `WorkspaceMirrorTest.savedCreationKeepsUndoWhenTheProviderFailsAfterMutation` | Sealing threw `WorkspaceFailure` after successful creation | Passed. Undo removed the file and its new directory |
| 4 | `BrowserProjectScopeTest.blankTabsClearThePreviousErrorAndCanBeReopened` | Prior hostless error stayed visible | Passed |
| 4 | `BrowserUrlFieldUiTest.aBlankTabOffersSearchAndItsErrorCanBeDismissed` | Google action missing | Passed |
| 5 | `WorkspaceMirrorTest.commandReportsRefusedLargeReplacementEvenAfterExitZero` | Sync failed, tool success flag stayed set | Passed |
| 5 | `AgentToolExecutorTest.nonzeroCommandExitIsAToolFailure` | Nonzero exit was reported as tool success | Passed |
| 6 | `BrowserProjectScopeTest.backUsesSavedHistoryBeforeClosingAndNeedsNoRendererAtTheStartPage` | Back tried to allocate a renderer before consulting saved history | Passed |
| 6 | `BrowserUrlFieldUiTest.systemBackAtTheStartPageClosesTheBrowserThroughItsCaller` | Back missed the browser close callback | Passed |

The final local Kotlin/JUnit run passed all 2,020 tests with zero ignored. It used the cached Android dependencies and Robolectric runner, compiling the app and tests from this branch. The first full run had five failures in the fault injection, reader fixture and shell result checks described above. The rerun resolved all five. The Python checks passed all 105 tests.

`BrowserUrlPolicyTest.addressWordsUseGoogleAndUrlsKeepTheirPolicy` and `ChatViewModelTest.aSavedCreationStillOffersUndoIfTheProjectProviderDisconnectsDuringFinalization` also passed in the full run. The standalone parent run of the latter hit a setup timeout before sending. The runtime JiTTest above reached and reproduced the finalization error on the parent.

## Device checks still open

- The 5,100-file test uses the real gate, runtime, mirror and both archives with a fake SAF provider. It measures provider enumeration and shared archived bytes. Real Android SAF timings and app-private hard-link support on the owner's device remain to be checked.
- The create-file test reproduces a finalization failure. The original device observation did not include the failing checkpoint operation or throwable.
- The browser tests exercise saved history and the start state. The reported jump into Android Settings was not reproduced. Verify system Back from the real page and check Back ends at the chat after exhausting browser history.

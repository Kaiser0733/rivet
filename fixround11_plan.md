# Round 11 plan

Base `93225e8c`. The cold SAF materialization and broken-Undo control flow are established in `round11-research.md`. The device report confirms the failures and timings. It does not identify the exact small-project exception.

## 26. Checkpoint reads only for affected paths

File tools already read and write SAF through `SafAgentWorkspace`. The checkpoint path goes through `RunCheckpointGate`, `RuntimeController.beginMutationCheckpoints` and `WorkspaceMirror.prepareCheckpoint`. A missing mirror forces `materialize` to open every document before either checkpoint exists.

Give project file tools a checkpoint backed by the authorized SAF tree and the tool's resolved mutation paths. Record absent files and ancestors without opening content. Save existing pre-images for the paths the tool may change, and capture the post state of those paths. An explicitly deleted directory requires its descendants. Reuse the checkpoint manifests, object storage and history where possible. Turn and run records need the first pre-image for each path and a separately tracked post state. Restore should validate the affected paths and leave unrelated files alone. Keep the existing reader for old full-tree snapshots.

A shell still needs a real worktree. Keep that preparation out of the before-mutation checkpoint. Retain validated staging progress in `WorkspaceMirror` across cancelled preparation and charge the shell's own time limit to the process. Capture the pre-images of changed paths at mirror sync before they can be published to SAF. A command can change any file it can reach, so it cannot declare a file-tool path list. Checkpoint protection is for writes back to the selected project.

JiTTests in `WorkspaceMirrorTest` and `RunCheckpointGateTest`. Run a real gate and tool with a non-null run ID, an empty private files area, and a 5,100-file SAF provider that counts content opens and delays each one. Assert bounded content reads at admission and a successful first creation. Exercise mixed create/edit/delete and shell-sync changes, turn Undo and run Restore. Check that conflicts preserve later external edits and that resumable mirror preparation reuses content already copied.

## 27. Undo and failure before mutation

`RunCheckpointGate.beforeMutation` currently catches setup errors, sets `checkpointBroken` and returns success. `afterMutation` then skips recording. Return the typed failure before a protected mutation runs. Delete admission and its approval copy need the same captured pre-image. Move the delete boundary out of the five-second tool-preparation path.

Separate turn seal in `RuntimeController` from run archive publication. A run storage failure must leave a usable turn checkpoint. Preserve approved delete behavior outside the project, cancellation semantics and old on-disk checkpoints.

JiTTests. Force a checkpoint error and assert the tool body is never entered. Hold or fail run publication and assert the turn still exposes Undo. Verify provider file creation and deletion through the gate and restore both, including a zero-byte delete.

## 28. Browser Back

`BrowserSession.back` currently uses two separate cursors. Its saved-history fallback calls `loadUrl`, which pushes native history, and later Back can choose that native history again. On completion, `updateActiveWindow` also appends a page different from the saved cursor, including a redirect reached while replaying Back. That can recreate the entry Back was trying to leave.

Use the tab's persisted history cursor for visible Back. Carry the target slot through page completion, replace it with the settled URL, and preserve the cursor when revisiting an identical URL. A logical history root returns `browser_no_back` so `BrowserScreen` closes the overlay through its existing callback.

JiTTest in the browser session tests. Load a home page and search results, simulate a redirect on Back, then assert the history index falls on each press and the root yields `browser_no_back` even if the old renderer can still go back.

## 29. Browser active page by project

`bindProject` saves a tab snapshot but clears the active ID and URL when restoring the project. `BrowserSnapshotStore` persists windows without persisting which one was active. An asynchronous DOM callback can also still address the new project's window map.

Persist the active window ID alongside the project's snapshots, commit its navigation state synchronously at the switch, and restore the saved cursor and URL before reopening. Tie late callbacks to their original store and tab. Use the existing fallback for snapshots written before the active-window marker.

JiTTest in `BrowserProjectScopeTest`. Persist two tabs, switch between two projects, then reconstruct the session. Assert the original active tab and its exact current URL return, including when the prior DOM snapshot callback never finishes.

## 30. Approval card details

`ChatScreen.ApprovalCard` clips its body to a 100 dp viewport. The scroll container has no visible way to discover the clipped remainder. Give the body room to grow and expose a scroll action when details overflow. Keep decision buttons visible.

JiTTest in the Compose approval-card tests. Show a long delete request in a compact layout, exercise the details scroll action and verify the end is reachable while Delete and Cancel stay available.

# Fix round 10

Base `89d64ac1`, the `batch/surface-fix` head fetched when this branch started.

## 1. One checkpoint baseline per first mutation

`AgentLoop.executePrepared` encloses `RunCheckpointGate.beforeMutation` in `withCheckpointDeadline`. The gate runs `preparePendingRunCheckpoint` before `beginCheckpoint` (`RunCheckpointGate.kt:265–308`, `638–642`). `RuntimeController.beginRunCheckpoint` and `beginCheckpoint` each call `WorkspaceMirror.prepare` (`RuntimeController.kt:401–406`, `487–497`). `prepare` walks local metadata and checks SAF drift. Each store then walks the local tree with its own `FingerprintIndex` and `CheckpointObjects`, in `RunCheckpointStore.begin` and `TurnCheckpoint.publish`. `WorkspaceMirrorTest.largeProjectCanCreateEditAndRunWithUndo` currently passes `runId = null`.

Keep a single checkpoint preparation in `RuntimeController` for the first mutation. Reconcile the mirror once and pass its verified manifest and the worktree to the checkpoint capture. Apply the existing checkpoint exclusions to that manifest and retain the distinct treatment of the goal progress file. Capture changed or still-unarchived content in one per-project object store. The turn record and deferred run record refer to the same prepared bytes. Read existing private archives and ZIP checkpoints from their original locations. Pruning shared packs must account for references from both histories. A warm capture uses the mirror's persistent fingerprints and its last post state. A provider without trustworthy change stamps still requires a drift probe. There is no SAF-wide generation to treat as proof of unchanged files.

Publish the turn checkpoint before attempting the deferred run record. Give optional run-record publication a small separate bound and leave the tool eligible if that publication fails or expires. Use the immutable object snapshot for that run record instead of re-walking the mutable worktree or making a second Git snapshot before the tool. Existing explicit restore boundaries retain their behavior. Use the verified touched manifest for command post snapshots when command sync can identify the changed paths. Keep conflict checks at mutation and restore boundaries.

JiTTest in `WorkspaceMirrorTest`. Register a deferred boundary with a non-null run ID and run the first mutation on 5,100 files through the real gate and executor. Count SAF child queries and content/object capture work for the first mutation and a warm follow-up. The parent must exceed the single-prepare bound. Check both histories and restore the exact before bytes, including removal of newly created paths. Add a gate test for a stalled optional run-record publication and verify that the mutation proceeds.

## 2. Approval cards

`ChatViewModel.answerApproval` resolves the approval, constructs `InternalContext.approvalReply`, calls `CodingSessions.appendApprovalReply`, and appends the same message to the live transcript. `CompactionNotice` and `AgentActivityProjection` render that context as a centered notice. Remove the writer and projection of this kind. Old rows should remain readable and hidden when loading an existing conversation. Preserve approval resolution and tool results.

JiTTest in `ChatViewModelTest`. Exercise approval and denial through the normal gate. Check live messages and the reopened transcript for absence of approval events. Keep the existing grant-delete Undo coverage and verify the model receives the correlated tool result.

## 3. Undo for file creation

`AgentToolExecutor` returns the created path from `create_file`. `RunCheckpointGate.afterMutation` passes that path to `RuntimeController.recordCheckpointPost`. `WorkspaceMirror.refreshTouchedFiles` copies the granted document and `TurnCheckpoint.recordPost` records the file and new ancestors. `ChatViewModel.sealTurnUndo` currently reports unavailable when the gate is broken or finalization fails. An earlier certified post snapshot can be invalidated by the second full reconciliation at `RuntimeController.finishCheckpoint` and `TurnCheckpoint.finish`. The device report does not identify the exception or whether it failed earlier in preparation.

Trace creation through the gate with the real run and turn identities. Distinguish post-capture failure from finalization divergence. Seal a captured mutation against its certified post manifest and retain live conflict checks when applying Undo. Use the created document's confirmed path and capture any newly created ancestors. Exercise root and nested creations, since Undo must preserve pre-existing directories and remove newly created ones.

JiTTest against the failing boundary found by the trace. A turn creates a file, saves its reply, publishes a one-file Undo row, and Undo removes the created file. Include a provider or finalization fixture that reproduces the failure on the parent. Preserve the existing check that Undo refuses a conflicting live version.

## 4. Browser start page, errors and search

`BrowserSession.newWindow` creates a window with `about:blank`. `selectWindow` restores that value into `activeUrl`; `userOpen` can pass it to `openVisual`, where `BrowserUrlPolicy.normalize` rejects the missing host. `BrowserScreen` already draws a start surface for a blank URL, but its submit handler passes every nonblank address directly to `openVisual`. Its error row offers Close and sometimes Retry.

Treat the blank tab as browser state across creation, selection and reopening. Reset the old page's error and avoid renderer navigation or URL validation for this state. Add a dismiss action for the error itself. Classify address-bar input as a URL or a search query. Preserve the existing policy for URL-shaped input, including blocked schemes and sign-in handling. Encode search input in Google's `q` parameter and use the same browser route for a visible Google action on the blank-tab surface.

JiTTests cover selecting and reopening a blank tab after an error, dismissing an error without closing the browser, and address classification for words, a single search term, domain/path, localhost, real URLs, and blocked schemes. Exercise the start-page Google action in a Compose fixture where the browser load can be observed.

## 5. Failed shell writes must report failure

`RuntimeController.runCommand` runs against the mirror. `finishForeground` calls `releaseCommandWorktree`, which calls `WorkspaceMirror.sync`. At commit, `SafWorkspace.writeFileFrom` rejects a replacement when the original exceeds the 8 MiB rollback limit. `WorkspaceMirror.sync` currently converts that specific refusal into `MirrorSync.Failed` with a path. `finishForeground` copies that state into `RuntimeCommandResult.sync`. `AgentToolExecutor.commandResult` can then return a model-visible result with `exit_code: 0`, `sync: failed`, and `sync_path`, but an unset `error` field and `AgentToolResult.error == false`. It also ignores a nonzero shell exit in the tool error flag. The original device tool response is unavailable. This code path explains how a successful mirror write can appear as a successful project write even though the granted document was preserved.

Retain SAF's protection and carry its refusal reason and path through mirror sync and the runtime result. Mark a failed or conflicted project sync as a tool failure even when the process exits zero. Mark nonzero terminal exits as failures. Preserve useful shell output as process output, and distinguish a pending sync from a committed write. Check large existing replacements before applying related project effects when the mirror has enough information to do so. Use tool receipts, not prompt changes.

JiTTests run a shell command through the real runtime and tool executor against an existing file over the rollback limit. Verify that the original SAF bytes remain intact and that the provider-visible result marks the refusal and names the path even with exit zero. Add an assertion for a nonzero exit. Check that successful edits and new files still sync.

## 6. Android Back from the browser

`RivetApp.kt:258–262` consumes Back for a visible browser and calls `BrowserSession.close` directly. `BrowserScreen.kt:149` handles Back only for options. `BrowserSession.back` uses WebView or saved-window history, but the Android Back path does not call it. The code shows the skipped browser history. It does not yet demonstrate the reported exit to Android Settings.

Give the visible browser a Back handler that dismisses options first, then uses available page history, then closes the overlay to chat. A blank start page must not create a renderer or fall through to Android. Keep host navigation sane for hidden renderer and non-browser destinations. Trace the Buy Me a Coffee route in the Android Back fixture and report whether exit is reproducible.

JiTTest exercises the registered Back dispatcher with history and with none. Check that the first Back traverses history and the terminal Back closes the overlay and returns to the chat. Cover a fresh tab so history lookup cannot turn blank state into an error.

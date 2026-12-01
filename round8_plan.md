# Round 8 plan

## 1. Toggle autonomy from chat

`ChatViewModel.send` calls an autonomy callback for both slash entry points. `RivetApp.kt:162–172` treats selecting the current value as a toast, and Settings uses the same callback. Give slash actions their own toggle target, backed by the same stored mode and existing confirmation path. Selecting the active mode from chat goes to Ask and reports that approval prompts are back. Settings remains a picker. JiTTest both slash commands and the Settings versus toggle target.

## 2. Show autonomy in existing chat chrome

`ChatHeader` has a fixed-height row for the sidebar, title and new chat. The current mode appears only in the slash palette. Reserve a small trailing text slot inside the weighted title space, before the new-chat button. Keep the approvals warning in the chat header, where it applies to every prompt, and keep the composer geometry independent of it.

Use the workspace copy of the frontend-design skill. Keep the existing typography and give the mode the chat theme's `labelSmall` role. The existing tokens are light canvas `#FFFFFF`, light ink `#17212B`, light error `#EC1313`, dark canvas `#15191F`, dark ink `#F3F6F9` and dark error `#F25A5A`. The display inherits the active scheme rather than adding color constants or a badge background. Layout from start to end is `[sidebar] [title ...] [mode] [new chat]`. The slot is empty in Ask. A composer badge would compete with the send controls and squeeze their narrow layout, so the header is the safer placement. JiTTest mode text, Ask semantics and stable header geometry at narrow and wide widths.

## 3. Bound checkpoint work at the cost of the work

`AgentLoop.kt:536–550` treats the project deadline before a mutation as a blocker. `ProjectToolDeadline.kt:18–29` puts preparation and checkpoint work on the same five-second clock. `RunCheckpointGate.kt:248–348` takes the lease and calls the backend. `RuntimeController.kt:447–474`, `WorkspaceMirror.kt:98–110` and `TurnCheckpoint.kt:60–123` confirm both SAF reads and local archiving or verification occur while preparing Undo.

Separate the short tool admission deadline from disk snapshot work. Eliminate repeated whole-tree reads where the mirror just copied or already holds the verified state. Continue to validate outside edits when merging changes, and keep the checkpoint archive and expected post-state checks. Use a separately bounded snapshot phase, sized against a measured fixture rather than a tool parse. Check the common direct-file and command paths with 5,100 files. JiTTest a full-sized fixture whose real preparation exceeds the parent's admission deadline and prove the mutations land and Undo can restore them. Record synthetic timings and keep the physical run open for the tester.

## 4. Cap foreground Run

`RuntimeController.kt:177–244` disables the process timer for registered commands and promotes on wait expiry. The tool schema accepts 30 minutes; the outer phase gives the requested time plus five seconds. Use the existing interactive two-minute timeout from `TermuxCommand` as the maximum foreground process time. Keep the model's smaller requested time. A foreground expiry ends the process and reports a timeout. Keep explicit persistent jobs available via `spawn_process`. JiTTest the normal registry path for expiry and the maximum accepted foreground duration.

## 5. Keep navigation available during approval

`RivetApp.kt:494–496` renders the head card in `ApprovalDialog`, whose modal intercepts navigation. `AgentApprovalGate.kt:28–43` waits on a deferred decision. Resolution, cancellation and turn cleanup can remove a request. The code has no expiry clock. Render the owner's approval in chat, preserve the background conversation link, and publish a visible lapse on actual cancellation or cleanup. Record the reason at the gate for device diagnosis. JiTTest leaving the chat with a waiting card and the lapse path separately.

## 6. Report whether the project delete kept Undo

`AgentToolExecutor.kt:396–425` labels staged external copies. The project path uses the TurnCheckpoint archive and emits only `deleted`; the system prompt documents only external results. Convey whether the project's checkpoint really covers the successful delete, retain external-delete semantics, and teach the prompt both cases. JiTTest a successful project delete with an actual checkpoint and the unavailable case.

## 7. Reconcile interrupted worker output

`WorkerSessionStore.kt:152–162` marks a persisted Running worker lost. The supervisor can store a declared write scope, and `FileScopeRegistry.kt:65` applies `WorkerWritePolicy`. The worker's tool messages can record a successful write before its final envelope, but a file found by scope alone does not establish authorship. Check scoped, persisted successful write receipts against the current file before describing the interruption. Preserve read-only defaults and report a recovered file without guessing which worker wrote the tester's untraced file. JiTTest matching receipt and file, stale or missing file, and no matching receipt.

## 8. Parallel chat runs

`SessionRunRegistry.kt:23,48–68` registers independent runs keyed by session. Worker capacity is managed separately in `SubagentSupervisor`. `provider/Http.kt:26` supplies the shared OkHttp client. Socket count alone cannot establish request serialization or prove what protocol the phone negotiated. Record the source verification and leave admission unchanged.

## 9. Give Settings a fixed drawer entry

`HistoryScreen.kt:115–141` has a header above the scrolling conversation list. The footer's Settings icon lives at line 254. `RivetApp` also routes Settings from other surfaces. Add a labelled Settings entry in the fixed drawer chrome and leave existing routes available. JiTTest finding it before scrolling and activating it.

## 10. Investigate the cold browser path

`BrowserHost.kt:32–36` constructs a WebView when requested. `BrowserSession.kt:2809–2832` waits for attachment and then for load, and reuses an existing renderer or same-URL page when possible. This proves distinct cold and warm paths, but not which stage crossed a deadline on Wikipedia. Report the existing log tags, a timestamped device capture procedure and any local measurement. Do not change browser behavior on this evidence.

## 11. Disambiguate the working folder label

`ChatViewModel.kt:863` resolves the provider display name and `ChatScreen.kt:469,498` passes only the name to the folder chip. `WorkspaceFolderPath.kt` already decodes external storage identities. Add a short parent hint to the visible label where known and expose the full path to accessibility. JiTTest equal display names from the parent and nested folders.

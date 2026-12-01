# Round 8

Base `07fb6229`. The plan was committed first as `5dfde32b` in [round8_plan.md](round8_plan.md). It records the line-level checks against the research before the implementation.

## Changes and JiTTests

Each red run used the production code at `07fb6229` and the new test.

| Item | Change | JiTTest and parent result |
| --- | --- | --- |
| 1. Slash autonomy (`ff1dc211`) | `ChatViewModel` reads the current stored mode when handling either slash command. Repeating it selects Ask and says “Approval prompts are on again.” Switching selects the requested mode and YOLO still requires confirmation in `RivetApp`. Settings keeps its explicit picker. | `ChatViewModelTest.slashAutonomyTogglesTheActiveModeAndSwitchesBetweenModes` expected Ask and got YOLO. |
| 2. Autonomy indicator (`ff02b2f6`) | `ChatScreen.ChatHeader` reserves a slot for a red, display-only YOLO or Basic YOLO label. Ask leaves the slot blank. | `ChatAutonomyIndicatorTest.activeAutonomyIsVisibleWithoutMovingTheComposer` could not find the active label. The test also compares composer bounds at 320 dp and 720 dp. |
| 3. 5,100-file operations (`0bdfd82d`) | `WorkspaceMirror.prepare` skips re-reading a newly materialized tree. The SAF walk reuses its stream buffer and checks free space once per staging pass. `AgentLoop` gives real before/after checkpoint walks 120 seconds each. `ChatViewModel` uses the same bound for detached seals. The five-second deadline governs tool parsing and pre-request setup. The existing archives, hashes and conflict checks still govern Undo. | `WorkspaceMirrorTest.largeProjectCanCreateEditAndRunWithUndo` got `project_timeout` from the first mutation. Its provider models a 2 ms open cost for the first 5,100 reads and verifies Create, Edit, Run, SAF sync, and full Undo under a 120-second integrated test deadline. `coldMirrorReadsEachDocumentOnce` counted 200 provider opens for 100 files on the parent and checks for 100 on the branch. |
| 4. Foreground Run (`2fea8c6b`) | `RuntimeController` passes a real process timeout even with `ManagedProcesses`. The cap uses the existing two-minute Termux default and honors shorter requests. Timeout stops the command and returns `timed_out` as a tool failure. The old promotion path is removed. Explicit `spawn_process` still starts background work. | Rewrote `WorkspaceMirrorTest.foregroundTimeoutStopsTheProcessWithoutHoldingTerminalAdmission`. Its parent returned a background process ID. The branch test checks a one-second deadline, process cleanup, a failed foreground record, and free terminal admission. |
| 5. Approval navigation (`13619244`) | `ChatScreen` shows the approval in its owning chat and keeps the other-chat link. `AgentApprovalGate` reports actual cancellations or stale review. `RivetApp` shows a toast across destinations and logs the token, session and reason. Approvals are signal-bound. | `ApprovalNavigationTest.aPendingApprovalLeavesTheSidebarUsableAndReportsItsLapseInSettings` saw the old modal persist in Settings. `ApprovalDialogStopTest` still covers the Stop button on the inline card. |
| 6. Delete and Undo (`e86152c0`) | `RunCheckpointGate` remembers the original Undo manifest. `AgentLoop` reports `undo_available` after the post-update, using that manifest and checkpoint state. Excluded paths and unavailable checkpoints report false. External deletes report their app-storage receipt. The tool description and system instruction explain both routes. | `ChatViewModelTest.successfulProjectDeleteReportsTheSameUndoAsTheChat` received `{"path":"notes.txt","deleted":true}` without an Undo field. `projectDeleteDoesNotPromiseUndoForAnIgnoredFile` got the same missing field for an excluded file and checks the explicit false result. |
| 7. Worker recovery (`29ca16ca`) | `WorkerSessionStore` checks the most recent successful hash-bearing write receipt for each scoped path it inspects. It fingerprints the current SAF file outside the DB mutex and checks the record again before saving. A match restores a Stopped worker record with verified files and an interrupted summary. | `WorkerSavedFileRecoveryTest.interruptedWorkerKeepsOnlyFilesVerifiedAgainstItsOwnWriteReceipts` expected Stopped and got Failed. It checks matching, changed, missing, out-of-scope, unattributed, and still-active records. |
| 8. Parallel runs | `SessionRunRegistry` admits turns per session. Workers have distinct scheduling in `SubagentSupervisor`. `provider/Http.kt` shares an OkHttp client, so socket count alone cannot establish how requests are scheduled. | Closed by source review. |
| 9. Settings (`bfc31712`) | `HistoryScreen.RivetSidebar` puts a labelled Settings link above the lazy list and keeps the footer link. | `SidebarSettingsTest.drawerShowsALabelledSettingsEntryWithoutScrolling` could not find the labelled entry on the parent. |
| 10. Browser first-load warning | Source trace below. | Investigation only, with the device capture below. |
| 11. Folder chip (`272cb732`) | `WorkspaceFolderPath` and `ChatScreen` show `/Bot` and `Clients/Bot` separately even when the provider returns the same display name. Compact controls keep the hint and expose the full bound path to accessibility. | `ChatAutonomyIndicatorTest.workingFolderShowsWhichBotDirectoryIsBound` could not find the parent path on the old chip. It checks both paths against a provider with duplicate names. |

## Local verification

The full local app JVM suite passed **1,976 tests**, with zero failures and zero ignored tests. All **11 JiTTests** in the table failed on `07fb6229` and passed on this branch. The terminal JVM suite passed **2 tests** and the Python suite passed **100 checks**.

The full-suite fixture review found persisted YOLO state leaking from the slash test into later approval tests. It now restores the original mode. The Compose tests use their own session registry, the command test identifies its own managed record, and the in-flight worker-stop test waits for provider entry (`053ce132`). The paused-worker join test counts completions because gate assignment follows provider start order (`14fbc47d`).

Release-mode D8 on the send classes reported `AgentLoop.run` at 16 registers and a peak of 47 in its constructor. `ChatViewModel.send` uses 9, and its turn peak is 168 in `startTurnNow`. The Kotlin classes were converted with `D8 --release --min-api 26` and measured with SDK build-tools 35.0.0 `dexdump`. This checks register counts locally. ART on the phone remains the runtime check.

The coordinator pins account for 36 added UTF-8 system bytes, 44 added foreground description bytes, 24 added delete description bytes and one fewer schema digit, for 103 added bytes. The token estimate moves from 7,382 to 7,416 for the device model and from 7,375 to 7,409 for the synthetic model. The test also recomputes both estimates from the assembled request.

## Browser first-load trace

`BrowserHost.kt:32–36` constructs the WebView when the renderer is needed. `BrowserSession.kt:2805–2827` reuses an existing renderer or allows up to eight seconds for attachment. `loadForInteraction` returns early for a matching WebView URL. Otherwise it calls `loadUrl` and allows up to 30 seconds for the latch completed by `onPageFinished` at line 2660. That proves a cold/warm difference. The Wikipedia trigger remains unverified. The paint recovery message comes from the separate recovery ladder around lines 1651–1680. The code does not measure the tester's cold elapsed time or log a line for every page-finished latch.

For the device check, start the capture before opening the browser. After a process restart, repeat the same Wikipedia action at the 2 GB setting twice without changing tabs or the URL. Save the first and second durations, exact tool results, and any warning text with their timestamps.

```sh
adb logcat -v threadtime -s BrowserHost:V BrowserMemory:V BrowserPaint:V RivetRun:V chromium:W AndroidRuntime:E > round8-browser.log
rg -n 'renderer|teardown|onRenderProcessGone|stale frame|recovered-with-ladder|phase=' round8-browser.log
```

The tool result distinguishes `browser_renderer_unavailable` from `browser_timeout` even when neither code appears in Logcat. A paint-recovery notice alone does not prove either deadline fired.

## Honest gaps

- The 5,100-file proof uses a SAF fixture with controlled open latency and a fake command process on the host. The reported 9 m 04 s was the earlier phone's displayed project phase, not a measurement of this branch or an isolated checkpoint. On the phone, repeat Create, Edit and Run against that project, then use Undo and check the original files and the resulting SAF tree. Run `sleep 600` as a foreground tool and confirm it times out at about two minutes without an active background entry.
- The tester's historical disappearance of an approval is unclassified. With a pending approval, leave through the drawer or switch chats, return before answering, then reproduce the lapse while away. Compare the token and session in the event below with the turn status. A process death needs the corresponding AndroidRuntime or activity-manager evidence.
- A recovered matching hash confirms that the worker recorded a successful write and those bytes were present at recovery. A scope alone confers no authorship. The tester's specific file had no captured receipt to check. Recovery is bounded to 20 distinct recent paths and five seconds per worker.
- The actual phone WebView path and provider protocol remain unmeasured. The two viewport checks run in Robolectric. The owner's phone is the final acceptance check for navigation, labels and the large-project path.

```sh
adb logcat -v threadtime -s RivetApproval:I RivetRun:D AndroidRuntime:E ActivityManager:I > round8-approval.log
rg -n 'Approval ended|reason=|phase=|FATAL EXCEPTION|Killing.*com.kaiser.rivet' round8-approval.log
```

# Round 7

## Phase 0 on `867137d6`

| Hunt | Verdict | Check |
|---|---|---|
| 1. Setup and turn close | Confirmed with an additional close path | `ChatViewModel.kt:1801–1814` bounds only the await of the detached start. `SafWorkspace.kt:663–671` signals cancellation but the provider call can still block. `ChatViewModel.kt:1839–1848,3053,3224` awaits both run-checkpoint and turn-checkpoint close. `SessionRun.kt:137–139` projects a reserved turn as streaming until the outer cleanup releases it. The supplied device evidence shows the answer before the run closes. It does not contain a trace identifying which close operation was blocked. |
| 2. Tool phase bounds | Confirmed for the full phases, refined for Termux | `RuntimeController.kt:155–167,260–280,447–471` holds its global operations lock during mirror prepare or sync. The process timeout only covers process execution. `AgentToolExecutor.kt` invokes edit actions without a deadline. `TermuxBridge.kt:186` already times out the reply wait. That wait does not cover result collection, output export or the rest of tool execution. The device trace does not identify the Termux substep. |
| 3. Recent folder and send target | Refined by a baseline probe | `ProjectsScreen.kt:65–68,92–102` sends the same selection as the picker. In `recentProjectSelectionUsesTheVisibleChatAndFolder` on the parent I seeded A and two B chats, pinned the older B chat, selected B and sent a real `create_file` through the executor. The chip, persisted binding, written file and reply all followed the older B chat. `CodingSessions.kt:310` sorts pinned rows before newer ones, which explains the wrong chat. The cross-folder execution reported on the phone did not reproduce. The supplied evidence contains neither its database rows nor a bound-workspace request trace. |
| 4. Capture after consent | Confirmed dependency, device substep unresolved | `PhoneCaptureService.kt:57–66,73–100` promotes the service, creates the projection, then requires a separate CAPTURE intent before grabbing any frame. Both waiting for that action and waiting for a frame can collapse to `phone_shot_timeout`. The evidence shows granted notification permission and zero notification records when inspected. It does not capture the exact service transition or time inside the armed window. I will remove the second action and report the actual failed stage. Android requires consent before the media-projection foreground service and a foreground notification. Posting permission is separate from starting that service. [Media projection service type](https://developer.android.com/develop/background-work/services/fgs/service-types#media-projection), [Notification permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission) |
| 5. Bound starter | Confirmed | `ChatViewModel.kt:962–975` explicitly requests a picker when the bound root already has contents. The Round 6 test seeded an empty root. The device evidence shows a populated pB. |
| 6. External delete Undo | Confirmed | `AgentToolExecutor.kt:396–421` stages the app-storage copy but returns only path and deleted state. `ChatViewModel.kt:3053–3085,3649,3670` rehydrates on failure and navigation but skips successful completion. |
| 7. YOLO appears inert | Refined | `ChatViewModel.kt:1136–1145` routes both slash commands. `RivetApp.kt:158–164` silently discards a request for the current mode. `ApprovalPolicy.kt:14–18` proves full YOLO skips every approval and Basic still asks for elevated actions. The device's persisted mode was not collected. |
| 8. Browser address | Confirmed for bare hosts | `BrowserOpenPreflight.kt:27–55` supplies a scheme only for loopback, so `BrowserUrlPolicy.validate` rejects a host such as `example.com`. That rejection matches the supplied banner. Settings already contains Browser memory. The Browser surface does not link to it. Explicit HTTPS renderer behaviour was not established. |
| 9. Recovered worker | Confirmed label and reason, refined tap claim | `CodingSessions.kt:1245–1256` synthesizes `interrupted`. `AgentActivityProjection.kt:110–145,157–167` maps it to Cancelled, omits a reason and only makes an await row openable if IDs exist in the result or args. The reported call args were unavailable. |
| 10. Foreign approval card | Confirmed | `RivetApp.kt:483–485` displays the global head over any chat. `SessionRunRegistry.kt:30–33` stamps requests from the latest active run, even if a different run made them. Its own projection already distinguishes the selected chat from the background card. |

No device was connected during Phase 0.

## Changes and regression tests

| Hunt | Change | JiTTest on `867137d6` and this branch |
|---|---|---|
| 1. Setup and turn closure | Checkpoint startup runs against a real deadline. Undo and run-checkpoint sealing capture their own IDs and finish off the turn path. Project journal copying has a deadline as well. | `ChatViewModelTest.turnClosesWhileItsRunCheckpointBackendIsHung` and `turnClosesWhileCheckpointMirrorIsHung` both hold the backend open until the assertion ends. The second fixture blocks a SAF cursor in the real mirror. The tests require a saved reply, a Done run and a released run slot. |
| 2. Project commands, edits and Termux | Project preparation, mutation checks and post-mutation scans have five-second deadlines. File tool execution has a 30-second deadline. The command and Termux wrappers bound the whole execution using the requested process limit plus five seconds. The global operations lock no longer surrounds mirror prepare, sync or checkpoint scans. | `AgentLoopTest.abandonedProjectAndTermuxCommandsReportTheTimeoutToTheModel` and `unresponsiveFileEditPreparationReportsTheTimeoutToTheModel` require the provider to receive a timeout error and answer while the original operation is still blocked. |
| 3. Recent folder | Pick the newest matching conversation irrespective of pins. The probe and regression check display, binding, transcript and file output together. | `ChatViewModelTest.recentProjectSelectionOpensTheNewestChatAndWritesInItsFolder` |
| 4. Phone screenshot | Consent starts a one-shot capture. The foreground notification offers cancellation. Errors carry the actual capture stage and the project save has a deadline. | `PhoneCaptureNotificationTest.foregroundNoticeOffersCancellationWithoutANewCaptureAction` and `PhoneCaptureToolTest.reportsTheFailedProjectSaveStage` |
| 5. Starters | A populated bound project installs the starter in its own subfolder and includes that path in the brief. Existing files stay in place. An unbound chat can open the picker. | `HomeStarterBindingTest.aStarterCardInAPopulatedBoundFolderInstallsInASubfolder` |
| 6. External Undo | A successful delete reports availability based on the staged copy. Its owning chat looks up the copy by turn ID and keeps the Undo row in the session projection. The first local run confirmed a readable backup but no row. `SessionRunSnapshot` dropped `externalUndo` in both directions, so updating the owner discarded the value before Compose saw it. | `ChatViewModelTest.successfulGrantDeleteShowsUndoWithoutReopeningTheChat` verifies the saved copy, visible control and restored file bytes. |
| 7. YOLO | The slash menu marks the active mode. Reselecting a mode acknowledges it, and turning on Basic states that sensitive actions still ask. Full YOLO keeps its confirmation on transition and skips approvals once active. | `SkillCommandSheetTest.slashMenuShowsWhichAutonomyOptionIsOn`. The parent fixture used its three-argument menu API and the same assertion. |
| 8. Browser | A bare public host uses HTTPS. Typed loopback retains HTTP. Browser memory is accessible from Page options. | `BrowserOpenPreflightTest.barePublicAddressesOpenOverHttps` |
| 9. Interrupted worker | Recover the failure reason and IDs from the current turn's recorded worker launches when an await had no explicit IDs. The resulting row opens the stored worker and the worker sheet shows the stored reason. | `AgentActivityProjectionTest.interruptedWorkerAwaitShowsTheFailureAndLinksItsWorker` |
| 10. Approval cards | The requesting run stamps its own session. The selected chat shows its own modal and alone accepts its approval token. Other chats can open the owning conversation from the advisory. | `ChatViewModelTest.backgroundApprovalCanOnlyBeAnsweredFromItsOwnConversation`. The rewritten test reverses the previous cross-chat approve and Stop contract. |

The cleanup commit removed seven main-source and ten test-source banners still present on this base. Three listed `SkillScriptGateTest.kt` comments were already absent with that file. The sweep found and corrected six broken contractions. The measured coordinator copy delta is +40 system bytes and −51 tool bytes. The resulting pins are 7,375 synthetic and 7,382 device-estimate tokens.

## Verification

The full app JVM suite passed **1,966 tests**, with zero failures and zero ignored tests. All **13 JiTTests** failed on `867137d6` and passed on this branch. The terminal JVM suite passed **2 tests**, and the Python suite passed **100 checks**.

Release-mode D8 compiled the final send-path classes with `--release --min-api 26`. The Android SDK `dexdump` reported these register counts.

| Scope | Entry registers | Peak |
|---|---|---|
| AgentLoop | `run` 16 | 45 |
| ChatViewModel | `send` 9, `startTurn` 18, `startTurnNow` 20, `startRun` 50, `prepareRunCheckpoint` 20 | 168 on the turn path |

Both peaks are below 256.

## Delegation gate follow-up

CI run `46453039604` failed in `ChatViewModelTest.coordinatorFinishesBeforeWorkerAndPostsTheLateResult` after 61 ms. The assertion had no approval, error or tool results.

`ChatViewModel.send` accepted the message and `acceptComposerMessage` set `streaming` and advanced `acceptedMessageCount` together. `uiState.value` reads the current run projection synchronously. A collector receives the replay from the asynchronous projection collector, which can still be the preceding idle state. The former test's `!streaming` predicate accepted that replay as the completion of the new turn.

I paused projection delivery, sent the prompt and confirmed that the synchronous state was streaming while the collected replay still had the pre-send message count. With the old predicate on `e2d68f52`, the JiT fixture reproduced the same failure message from CI. The rewritten predicate waits for the same chat to accept the new message before interpreting idle as completion, and checks that the approval names the spawn call. The focused test passed on the branch and still verifies that the coordinator answers while the worker is live and that the late worker result reaches the saved chat.

The follow-up full local app JVM suite passed **1,966 tests** with zero failures and zero ignored tests. Both terminal JVM tests and all 100 Python checks also passed. This was a test-only change.

## Device checks

The supplied evidence establishes the stalled answer and missing capture. The device was unavailable for a new run. The tester still needs to send while the large project or a tool stalls, capture a real frame after Android consent, exercise the browser on HTTPS, and switch between chats while one waits for approval. A provider that ignores cancellation can occupy its own I/O thread until it returns. A timed-out tool can have effects already committed to disk or in Termux. The timeout result asks the user to check before retrying. A worker whose ID was never recorded cannot safely be linked to a transcript by guessing.

# Round 6

## Phase 0 verification on `46096d58`

| Research claim | Verdict | What I checked |
|---|---|---|
| #1 A run can stall before the first provider call | Refined | `ChatViewModel.kt:1738–1740,2270,2588–2590` places checkpoint setup before dispatch. `RunCheckpointGate.kt:155–175` and `RuntimeController.kt:530–537` hold their locks through `prepare`. `TurnRunContext.kt:49–61` logs phase boundaries, but the parent's `checkpoint start` marker is inside the runtime call **after** mirror preparation. A deadline and a phase marker must cover preparation too. The tester's zero-socket observations lack phase traces, so the exact call for each incident remains undetermined. |
| #1a Two nested SAF searches deadlock on the dispatcher | Refuted | `SafWorkspace.kt:30,467–471,613–625` uses a dispatcher limited to two concurrent executing coroutines. The nested `withContext` uses that same dispatcher. `twoSearchesOnOneWorkspaceBothComplete` made both reads meet at a latch inside the same fake provider. Both searches reached it and each found its match on the parent. |
| #2 A large directory makes mirror setup quadratic | Confirmed | `WorkspaceMirror.kt:563–590` resolves again during both fingerprinting and copying. `SafWorkspace.kt:115–123,484–497,530–548` scans a unique filename's entire sibling cursor each time. Recursion repeats the lookup for directories too. G9 supplies the device A/B with 5,100 files. |
| #3 Selecting B rewrites A while sends still target A | Confirmed | `ChatViewModel.kt:932–991` ordinary selection calls `setWorkspace` on the original session. `CodingSessions.kt:132–135` updates that row. `send`/inbox dispatch keep the original owner and ID. `ProjectBinding.kt:5–17` already has no mismatch enum on this parent. Access loss is a separate notice. |
| #4 Stop discards title eligibility | Refined | `CodingSessions.kt:349,426–444` creates, claims and deletes the marker. `ChatViewModel.kt:2475–2480,2900–2905` consumes it on Stop. Startup's check at `805–817` requires `!restored.interrupted` plus a valid answer and pending marker. The research has the polarity reversed there. The missing marker explains the later untitled success. |
| #5 Displayed SAF path addresses the wrong grant | Confirmed | `SettingsScreen.kt:655`, `GrantLabel.kt:8–12`, `GrantedFolders.kt:31–39`, `GrantPath.kt:12–20` and `ChatViewModel.kt:2317–2324` establish the display/lookup mismatch and absence of discovery. A missing grant returns `grant_missing`; the tester's empty-folder statement is model behaviour with no corresponding tool result. `RoutedAgentWorkspace.kt:62` does separately collapse a failed inbox enumeration into an empty list. External-delete copies are staged by `AgentToolExecutor.kt:389–395`; the prompt describes only the absence of write Undo. |
| #6 Screenshot copy can discourage a call | Refined | The cloud tool deck includes `phone_shot` at `ChatViewModel.kt:2310,2464–2473`. `PhoneCaptureTool.kt:16–42` performs capture and saves before the vision check. `PresentedFiles.kt:28–34` renders the saved path independently of model vision. The tester observed the model repeat the warning without calling the tool. Attribution to that copy requires a repeat with the same model on the phone. |
| #7 A bound starter still opens the picker | Confirmed | `StarterGallery.kt:86–104` has only the picker route. The VM installs after picker return (`ChatViewModel.kt:934–967`) and `openPendingStarter:2016–2022` compares raw tree strings. |
| #8 A completed worker cannot be reopened | Refined | The Compose probe `finishedWorkerIsTappableAndExpandedStateSurvivesRestore` tapped the outer Completed header and inner group, then delivered the expected worker ID. Only the assertion **after saved-state restoration** failed. The two effects at `ChatScreen.kt:1020–1022,1227–1229` reapply collapse after restore. `ChatViewModel.kt:1240–1241,889–904` separately clears terminal workers and only recovers resumable runs. The device's original tap sequence remains unknown. |
| #9a A stopped create can leave an empty file | Confirmed | `AgentToolExecutor.kt:318–329` separates creation and write. The SAF document is already committed inside `SafWorkspace.kt:371–389` before the cancellable read/write, with no rollback. The device's zero-byte artifact corroborates that failure shape. |
| #9b A checkpoint failure can replace Stop with the Undo banner | Refined | `RunCheckpointGate.kt:265–282,335–349,563–568` propagates preparation or post-record failure to `Broken`. `ChatViewModel.kt:2991–2994` publishes it while the stopped owner still has the slot. The neighbouring exception branch checks `userCancelled`. No device checkpoint phase log names the exact failure. |
| Improvement #12 Worker model metadata clips | Confirmed | `ChatScreen.kt:1281–1296` gives metadata the middle column between title and outcome, then restricts each line to two lines with ellipsis. |

The search and Compose observations used the locally compiled parent and Robolectric. The device was absent from `adb devices` when I checked.

## Implementation and JiTTests

| Phase | What changed | JiTTest | Parent `46096d58` / Round 6 |
|---|---|---|---|
| 1. Linear snapshots | The mirror follows listed document IDs for recursion, fingerprints and copies. It queries each directory once per pass. | `WorkspaceMirrorTest.wideMirrorSnapshotsUseOneChildQueryPerDirectoryPass` | 3,081 child queries / at most 6 child queries, for 512 files and three passes |
| 1. Pre-request stall | Mirror preparation and initial checkpoint creation have a five-second timeout. Timeout cancels setup and dispatches the provider request with an advisory. The global operations mutex and project write lease are released across SAF preparation. | `ChatViewModelTest.providerDispatchContinuesWhenCheckpointPreparationIgnoresCancellation`, `WorkspaceMirrorTest.runCheckpointWalkReleasesGlobalRuntimeOperations`, `RunCheckpointGateTest.initialSnapshotDoesNotHoldTheProjectWriteLease` | All red on parent / all green. The provider ran while the fake checkpoint backend was still waiting. |
| 2. Binding | Opening another project opens its existing chat or creates one. A new empty unbound chat can take its first binding. The explicit **Move this chat** action updates one row. An already-running turn keeps its captured folder and the next turn uses the new binding. | `ChatViewModelTest.openingAnotherFolderSelectsItsConversationAndPreservesTheFirst`, `changingFolderDuringSendKeepsTheCurrentTurnAndMovesTheNextTurn` | Opening B overwrote A on the parent. The rewritten navigation test replaces `changingTheFolderKeepsTheConversationAndItsTranscript` and verified the parent failure. The in-flight move test uses the new explicit entry point and checks the provider receives the right guidance for each turn. Both passed on the branch. |
| 2. Starters | A card installs into the empty writable bound project and starts the brief. A picker is reserved for cases where a usable empty folder must be chosen. Equivalent SAF trees match when opening and projecting the brief. | `HomeStarterBindingTest.aStarterCardInAnEmptyBoundFolderStartsWithoutOpeningThePicker`, `ChatViewModelTest.starterUsesTheEmptyBoundProjectAndRunsTheBriefWithoutAPicker`, `StarterInstallTest.pendingBriefRecognizesEquivalentFolderGrants` | The same Compose card opened the picker on the parent and started the bundled project without it on the branch. The equivalent-URI test was red on the parent and green on the branch. The cached-archive fixture also passed on the branch. |
| 3. Titles | Stop re-arms an unclaimed marker and preserves a pending one. A cancelled turn does not request a title. The next completed turn may claim it, with one in-flight title request per session. | `ConversationTitleLifecycleTest.cancelledTurnNeverStartsTitleRequestButTheNextCompletedTurnDoes` | Rewrites the former “never regenerates later” contract. Timed out waiting for the next title on the parent. The next completed turn requested exactly one title on the branch. |
| 4. Grants and error copy | Settings shows the canonical path. The provider sees live IDs and can list `grants`. The full SAF path shown in Settings is an alias. Routing and external delete recovery use the same canonical target. An unavailable listing gives its path and an error. The prompt says that an external delete keeps an app-storage copy when Undo is offered and that external writes have no Undo. | `ChatViewModelTest.grantedFoldersAreDiscoverableAndTheirDisplayedPathsResolve`, `InboxRoutingTest.anUnresolvableInboxIsNotReportedAsEmpty` | The parent had no grant inventory in the request and returned an empty result for a missing inbox. Both branch tests passed. |
| 5. Screen capture | The screenshot instruction is separate from continuous screen monitoring. The tool result retains the project path and tells a text-only model that the screenshot is visible to the user in chat. | `PhoneCaptureToolTest.attachesPngOnlyForVisionAndLabelsRivetsOwnScreen` | The parent omitted the user-visible delivery copy. The branch returned the project path and produced an inline deliverable with no model image attachment. |
| 6. Workers | Both transcript folds only auto-collapse on a live-to-finished transition. Stored terminal workers remain reachable through Tools and transcript rows between turns and after restart. | `TranscriptWorkerFoldTest.finishedWorkerIsTappableAndExpandedStateSurvivesRestore`, `ChatViewModelTest.finishedWorkerStaysReachableAfterRestartAndTheNextSend` | The parent closed the restored fold and did not reload the completed worker. Both passed on the branch. |
| 7. Stop and file creation | Creation with content rolls back the exact just-created SAF document when a write fails or Stop arrives before the operation returns. The checkpoint Broken advisory cannot replace the Stop notice. | `SafWorkspaceTest.cancellationAtSafCreateCommitRemovesTheFileWithoutReplay`, `failedCreateContentWriteDoesNotLeaveAnEmptyFile`, `ChatViewModelTest.stoppedTurnKeepsItsStopNoticeWhenUndoWasBroken` | The parent left one file after cancellation, retained the file after a failed write, and replaced the Stop notice. The branch rolled both unfinished creates back and preserved the Stop notice. |
| 8. Worker model row | Worker model, context window and price details wrap within the row. | `TranscriptWorkerFoldTest.workerModelAndCostWrapWithoutClipping` | At a 180 dp viewport the parent allocated 98 pixels to the model details. The branch gave them at least 160 dp and laid out the complete line without ellipsis. |

The coordinator baseline was remeasured from both compiled revisions. The system prompt grew from 2,400 to 2,591 UTF-8 bytes. The tool deck shrank from 14,616 to 14,603 bytes. The 178-byte net change moves the synthetic and device estimates from 7,319 and 7,326 to 7,378 and 7,385 tokens. The tests still derive the estimate independently from the actual request fields.

## Local verification

The final app JVM suite passed **1,955 tests** with zero failures and zero ignored tests. The offline JUnit and Robolectric run used the compiled branch classes with JDK 17. I reran the whole suite after correcting the request projection, cached starter checksum and mirror replacement fixtures.

The terminal JVM suite passed **2 tests**. The Python script suite passed **100 tests**.

D8 compiled the final send-path class files with `--release --min-api 26`. The SDK `dexdump` read the register counts.

| Scope | Entry registers | Peak |
|---|---|---|
| AgentLoop | `run` 16 | 45, constructor |
| ChatViewModel turn path | `send` 9, `startTurn` 18, `startTurnNow` 20, `startRun` 50, `prepareRunCheckpoint` 20 | 181, `startTurnNow` coroutine's `invokeSuspend` |

The ChatViewModel class and its generated classes also peak at 181. Both peaks are below 256.

## Device checks and limits

- The tester phone was unavailable locally. The release-mode DEX check measures registers. The owner still needs to send from the large folder and try switching projects, moving an existing chat, tapping a starter, stopping a create, reopening a finished worker and requesting a screenshot on the phone.
- The screenshot fixture proves user delivery from the saved path without a model image attachment. It cannot establish whether the particular live model will choose the tool or how Android's screen-capture consent flow behaves on the tester phone.
- A provider that ignores cancellation can keep its own background I/O occupied after the setup timeout. The turn does not wait for that I/O. Rolling back file creation still depends on the SAF provider honoring document deletion. A refusal is logged.

# Conversation title lifecycle follow-up

## Root cause on 1e27ce30

The JUnit XML identifies the assertions behind the method-entry line numbers in the job log. `ConversationTitleLifecycleTest.kt:106` expected three requests and observed two in runs `46223331741` and `46226168539`. The first reply and its title request had both succeeded. Line 259 expected two requests and observed one in the second run. That one was the cancelled turn’s coding request. Both assertions read the count before the follow-up reached the provider.

Both tests wait for `!streaming && acceptedMessageCount == 2` (`ConversationTitleLifecycleTest.kt:105,258`). Row #3 moved the counter increment onto the durable inbox write (`ChatViewModel.kt:1088–1094,1132–1149`). The inbox can acknowledge after Stop or during successful-turn cleanup while the next turn is still waiting to start. `stopRun` publishes non-streaming state before cancelling and joining the old job (`3393–3415`). Successful completion publishes the reply (`3189–3201`), schedules the title (`2875–2888`), then releases the reservation at the end of cleanup (`2097–2103`, `SessionRun.kt:134–138`). The inbox drains on its own coroutine, waits for readiness and any finishing job, and only then appends the user bubble and starts its provider request (`1156–1189`). The state used by the tests can therefore become true in the handoff. On `f2814f89`, a send during cleanup joined the old job before re-entering Send, where the counter and streaming state advanced with the user bubble.

The failing assertion comes after the initial title decision. Title eligibility comes from the durable marker (`ChatViewModel.kt:2475–2478`, `CodingSessions.kt:424–439`). Cancellation during the provider call clears that marker in non-cancellable cleanup (`ChatViewModel.kt:2898–2917`). The request counts place both failures in the inbox handoff, before the follow-up can exercise its context preflight or worker completion. The transcript counter also drives message animation and scrolling (`ChatScreen.kt:611–614,708–714`), so counting a queued acknowledgement there affects the UI as well as the tests.

## Fix

`composerAckCount` advances when the inbox write commits or when an immediate send adds its bubble. The composer uses it to clear the draft. `acceptedMessageCount` advances with the transcript bubble and the streaming flag in one state update. A queued send shows its queue status immediately and joins the owning turn's cleanup before dispatch. The title tests observe that handoff directly and check the provider counts, saved transcript and title. The cancellation test submits the follow-up as soon as Stop publishes its state, while the cancelled job still owns the slot.

## Before and after

| Regression | `1e27ce30` | Fixed branch |
|---|---|---|
| `firstSuccessfulTurnTitlesNewConversationWithoutChangingEvents` | Both CI runs observed 2 requests at the follow-up assertion, which expected 3. | The first reply and title take 2 requests. The follow-up brings the total to 3 and the transcript to 4 events. |
| `cancelledTurnNeverStartsTitleRequestOrRegeneratesLater` | CI and the hardened local test observed 1 request where 2 were expected. | Two coding requests, zero title requests, the title stays `New session`, and the pending title marker is clear. |
| `queuedFollowUpAcknowledgesTheDraftBeforeItEntersTheTranscript` | The held-provider fixture waits for the original combined acknowledgement. The inbox contains the follow-up and the transcript counter reads 2 while one prompt is visible. | The same inbox write acknowledges the draft while the transcript counter stays at 1. The counter reaches 2 when the follow-up starts. |

All 13 title lifecycle tests passed locally. The full app JVM suite passed **1,941 tests** with zero failures and zero ignored tests. Both terminal JVM tests passed. The release-mode D8 check reported **16 registers** for `AgentLoop.run` and a **45-register peak**, within the requested ceiling of 49. The CI evidence above covers the parent SHA. Verification of this fix is local.

# Gate audit fixes

Base `f2814f89` (the run-budget fix). Scope is the 15 DELETE and DOWNGRADE rows in hb’s audit.

## Baseline findings

- **#2–4.** `ChatViewModel.send` refuses a busy or loading chat at delegate entry and even reports false when it schedules a send after cleanup. The composer independently disables Send. `canStartRun` counts all active sessions and also sits on retry and Resume paths. Local inference has its own queue. Unknown slash input is acknowledged without appending it to the transcript.
- **#5–6.** SQLite writes individual messages and has no 512 KiB check on an ordinary save. The legacy codec rejects oversized values, SQLite compaction rejects oversized projections, and the coordinator preflights tool batches using the same threshold. The context preflight is strict for local models, while a cloud model can still turn an actual provider overflow into a Rivet-only stop on the forced path.
- **#9, #12–13.** The connectivity callback cancels a running coordinator or its cloud workers. The approval queue enforces expiry both while waiting and while granting. Battery optimisation already leaves the provider running, but a modal interrupts the owner.
- **#25, #27.** New worker spawns already return a retryable capacity error. The supervisor retains queue machinery for previously queued work. The coordinator separately holds a complete answer for up to ten minutes and may run the provider again after worker results arrive.
- **#33, #37.** A browser action currently releases its driving lease after the action, although the lease comment describes run-long ownership. SQLite evaluates the size threshold after every database operation and deletes eligible chats automatically.

## Changes and JiT coverage

| Audit row | Behavior on this branch | JiT regression or device check |
|---|---|---|
| #2 DELETE | Removed the cross-chat count check from Send, retry, Resume and turn startup. Local inference keeps its separate serialization. | `aThirdCloudConversationStartsWhileTheFirstTwoAreStillRunning` |
| #3 DOWNGRADE | Busy and preparing chats accept ordinary sends into a FIFO SQLite inbox. The composer acknowledges only after the write, shows the queued count, and wakes the originating chat when it is ready. The transcript and inbox removal commit in one transaction. A recorded interruption still requires Resume or Dismiss before queued work starts. | `busyChatAcknowledgesAndSendsItsDurableInboxInOrder`, `queuedPromptsSurviveReopenAndConsumeWithTheTranscript` |
| #4 DELETE | Unknown commands and slash paths go through the same send path as any user text. Recognized built-ins and installed skill gestures still dispatch at token boundaries. | `unknownSlashAndAbsolutePathsAreOrdinaryPrompts` |
| #5 DELETE | Legacy UTF-8 history and SQLite projections can exceed 512 KiB. Removed aggregate and reservation vetoes from the run loop. The byte threshold still triggers proactive compaction and bounds damaged-projection reconstruction. Per-tool result caps and journal receipts still apply. | `largeSerializedSessionRoundTrips`, `storedOversizedSessionStillDecodes`, `oversizedLegacySessionMigratesToSqlite`, `mutationNearFormerSessionCapStillRunsAndKeepsItsReceipt` |
| #6 DELETE | The turn attempts stubbing and compaction. Without a usable summary, the fallback can retain the latest user request and recent correlated group. A still-oversized request reaches the provider, whose overflow remains the error if no smaller request can be retried. | `oversizedProjectionStillReachesProvider`, `latestUserTooLargeForEstimateRemainsIntact` |
| #7 DOWNGRADE | Larger text edits can use the 16 MiB whole-document memory bound, up from 1 MiB. Successful writes above 1 MiB include a warning. Terminal edits and paged reads serve larger files under their existing rules. Hash conflicts and verified SAF rollback still apply. | `editsOverOneMiBSucceedAndReturnALargeFileWarning` |
| #8 DOWNGRADE | The tool returns up to 50 entries and a next offset, subject to its existing result-size limit. SAF identity checks scan the cursor for matches. Recursive approval stamps stream file content and SAF performs the recursive delete. Restrictions on Undo coverage still apply. | `largeDirectoriesListInPagesAndCanBeDeleted` |
| #9 DELETE | Removed the connectivity callback, resume trigger and pause notification. Legacy journal reasons still decode. Provider retry and system-timeout recovery keep their existing paths. | `connectivityLossDoesNotCancelOrRestartTheProvider`, `systemTimeoutPausesWithoutLosingTheRun` |
| #12 DELETE | A pending approval waits for grant, deny or cancellation. Grant still revalidates the reviewed target. | `approvalStillExecutesAfterTwoMinutes`, `approvalChecksLiveDetailsBeforeGranting` |
| #13 DOWNGRADE | Moved the one-time battery suggestion into a dismissal row with a system Settings link. The battery exemption preference and the thermal/low-battery runtime checks keep their existing roles. | Phone check on a fresh install with optimisation enabled. Send while the advisory is shown, confirm the reply arrives and the Settings link opens without a modal. |
| #14 DOWNGRADE | At 200 facts the notebook consolidates equivalent lines, keeps every distinct fact, and suggests review. Above 400 facts a remember still saves. The bounded model view prioritises recent notes and the full notebook stays available to the owner. | `rememberingBeyond400FactsSavesAndCompactsDuplicates` |
| #25 DOWNGRADE | Two running workers became a recommendation. The third can start with a capacity notice, and the running count and existing Stop control are visible to the owner. File overlap, one local worker, depth and per-run spawn rules still apply. | `thirdWorkerStartsWithAnOwnerVisibleCapacityNotice`, `thirdCloudWorkerCanStart` |
| #27 DOWNGRADE | The coordinator saves its answer immediately. Live workers remain visible. Each late terminal result becomes a durable transcript notice and the owner can stop a worker from its detail sheet. | `coordinatorFinishesBeforeWorkerAndPostsTheLateResult` |
| #33 DOWNGRADE | Driving actions wait in a cancellable per-run renderer queue instead of returning `browser_busy`. Reader-only tool calls bypass the driving queue. Sensitive-field and SSO checks still apply. | `secondDrivingActionWaitsAndRunsInsteadOfReturningBusy` |
| #37 DOWNGRADE | 512 MiB of occupied SQLite pages triggers an advisory linked by copy to History. SQLite can reuse pages after owner-initiated deletion. There is no background deletion or last-resort export-and-delete policy. | `storageThresholdWarnsWithoutDeletingAnyConversation` |

### Tests retired or rewritten

- Slash tests now verify ordinary messages through the provider and retain known-command and skill-gesture coverage. Removed assertions against the unknown-command detector.
- Removed AgentLoop tests that exercised only injected aggregate-cap vetoes. The project-backed mutation test now verifies that the old byte threshold cannot stop a real tool call, with its receipt persisted. Per-result size, Basic YOLO, checkpoint and genuine storage failure tests still cover their own paths.
- The stop-during-preparation test now verifies that Stop preserves the accepted message and wakes the queued send. The former 5,001-entry mirror-failure fixture injects a real SAF read error because large directories now list successfully. The paged-read fixture uses a file beyond the new memory bound.
- Rewrote the codec, DataStore and migration cap tests as large-session round trips. Removed the simulated session-limit exceptions and copy pins. Kept tests for real persistence failure and lost execution receipts.
- Context tests now verify preservation of the latest input and propagation of the provider's overflow. The summariser failure case verifies that a still-sendable transcript survives.
- Replaced network-pause expectations with a connectivity callback test while a provider request is active. The journal test still covers system timeout. Replaced approval-expiry expectations with a grant after the former deadline.
- Replaced two-worker rejection and idle-hold assertions with tests for admission, retained read-only and overlap behavior, independent coordinator completion, and one-time delivery of worker results.
- Replaced browser lease ownership and rejection tests with concurrent queue execution. Replaced automatic SQLite eviction expectations with retained data and an advisory.

## Verification

Release-mode D8 8.9.35 with min API 26 and the Android 35 library passed `scripts/verify_agent_loop_dex.py`. Public `AgentLoop.run` uses **16 registers** and the peak is **45** at `AgentLoop.<init>`, under the ceiling of 49. The check used the compiled AgentLoop class family directly.

The terminal JVM tests passed 2/2. The Python checks passed 100/100.

Directory pagination adds 73 bytes to the list tool definition and the obsolete editor rule removes 29 bytes from the system prompt. The 44-byte net change moves the pinned empty-request estimates from 7,304 to 7,319 and from 7,311 to 7,326. The request still has 50 tools and the meter stays at 46% for the pinned 16,000-token model.

All 18 primary JiT regressions failed on `f2814f89` and passed in the branch suite. They cover all 14 JVM-reachable rows. The parent refused the third cloud chat and a busy send, dropped unknown slash text, and stopped the near-cap tool call. It exhausted the oversized context locally, rejected the new directory page offset, paused after a radio loss, lost the two-minute approval, rejected the extra memory fact and third worker, held the coordinator answer, returned the browser busy error, and reduced three saved chats to one. The parent fixtures used its existing persistence interface. The separate inbox transaction regression uses the new schema and passed on the branch.

The final full app JVM run passed **1,940 tests across 324 test classes**, with zero failures and zero ignored tests. The net two-test decrease from 1,942 reflects the obsolete gate assertions retired above and the new tests added here. The failed-summary case now uses one summary attempt, then sends a smaller projection while retaining the canonical transcript. A completion test also verifies that worker cleanup preserves the final SQLite notice write.

## Phone acceptance and gaps

Phone acceptance is pending. The local DEX check measures register allocation. Actual ART loading, browser timing, radio recovery and the battery advisory still need the owner’s phone. For the inbox check, queue a prompt with an attachment, wait for the acknowledgement, restart Rivet and reopen that chat. If Android interrupted its active turn, use the existing Resume or Dismiss action and verify the queued message runs once. During a worker run, switch chats, confirm the coordinator answer is available, then return for the late result or stop the remaining worker. SAF directory pages follow the provider's enumeration order and can change if external files are inserted or removed while paging. An Android process death can interrupt a live worker. Its journal recovery remains a separate action from receiving a background notice while Rivet is open.

# Run-budget interruption and request cost

## Root cause on be895b8c

The zero-step interruption reads accumulated spend before the request. `ChatViewModel.kt:1678–1701` starts a project run with no new usage and loads `SpendStore.month()` into its ledger. At 2609, the coordinator calls `checkSpendBeforeRequest` before constructing or streaming the main request at 2616–2627. The worker does the same through `WorkerRunner.kt:250`. `RunSpendLedger.kt:147–154` evaluates both scopes and latches the pause. At `SpendGuard.kt:92–100`, reaching either the current run or the persisted calendar month's ceiling is sufficient. Defaults are $1 or 500,000 tokens per run and $15 or 5,000,000 tokens per month (43–44). The calendar-month counters live in app preferences and are shared by sessions and providers (`SpendStore.kt:40–63`). An unpriced model still participates in the token branch. Zero new steps says nothing about the monthly counter.

The preflight publishes the transcript notice, requests a Budget pause and throws `CancellationException("Run budget reached")` (`ChatViewModel.kt:1788–1795`). The cancellation escapes `turnSupport` and finalization saves a paused run, including `lastCompletedStep == 0`, for the interrupted-turn row (`ChatViewModel.kt:3118–3136`, `RunJournal.kt:23`, `ChatScreen.kt:1741–1770`). Raising the cap supplies transient overrides (`RunSpendLedger.kt:69–79`) which reset at the next run (`55–65`). The action can therefore make a single request work while leaving the shared condition for the next turn.

Two temporary full-send regressions on `be895b8c` seeded only the current month's 5,000,000 tokens in the real spend store, with the default caps and zero run usage. The first project chat used `minimax-m3.1-flash`, the prior-history chat used `gpt-6-luna`. Both saved the exact zero-step recovery message and transcript notice with zero calls to the provider. Both failed the assertion that the provider receive the prompt. This proves the path and sufficient condition. The phone's saved cap values and totals were unavailable.

### Per-request accounting

There is no charge for a new request in the preflight. In the post-response path, the ledger records reported usage or estimates the entire sent request and output if usage is absent (`ChatViewModel.kt:2657–2684`, `SpendGuard.kt:126–135`). The estimate includes the system prompt, replayed history, tool descriptions and parameters. Each request really sends its input again, so those tokens belong in input usage. The estimate assumes cold input when the provider supplies no cache evidence. SQL usage rows and the spend ledger are separate records. Titles and compaction have their own SQL usage entries, so work recorded there is broader than the budget accumulator.

The estimated dollar cost can double-charge overlapping token buckets. The OpenAI-compatible adapter stores total prompt input, cached input within it, total completion output, and reasoning within it (`Usage.kt:12–21`). `SpendGuard.cost` charges all input plus cache reads, and all output plus reasoning (73–79). With 1,000 input including 600 reads and 200 output including 80 reasoning, at illustrative rates of $2 cold input, $0.20 cache read and $8 output per million, the existing estimate is $0.00436. Disjoint buckets cost $0.00252. Anthropic reports separate cold input, reads and writes. Its fallback token and cost calculations omit cache writes, and the token fallback also omits cache reads. Gemini reports thoughts separately from candidate output. Provider totals and billing remain authoritative. [OpenAI prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching), [Anthropic prompt caching](https://platform.claude.com/docs/en/build-with-claude/prompt-caching), [Gemini usage metadata](https://ai.google.dev/api/generate-content#UsageMetadata)

### Cacheable front

`coordinatorRequest` builds stable system text and projects the saved messages (`ChatViewModel.kt:1326–1347`). `modelMessages` discards all but the latest snapshot for each volatile class at the snapshot's original position (`InternalContext.kt:196–240`). Replacing a goal snapshot can remove a message from well before the latest user turn. Goal content includes time and last progress (`GoalMemory.kt:259–273`). Skill catalogs, toolchain state, run state, worker-pool snapshots and rollback notes have the same positional risk. Archive evidence is already placed at the latest user boundary (`ArchiveRecall.kt:100–105`). A newly committed compaction summary changes the projected history independently.

Two outbound coordinator projections on the parent used identical system text and six completed question/reply pairs. The second request added a user/assistant pair and a newer goal. Using the actual OpenAI-compatible message encoding, the first/second requests were 7,275/7,386 bytes including the system text and shared only 1,101 bytes of exact prefix. The first mismatch was the old goal snapshot, so none of the six unchanged pairs remained in the matching front. The request estimator counted 2,756/2,833 tokens. The test failed because the completed pairs did not occupy the same leading message positions. The byte comparison measures the opportunity for reuse. Actual cache hits depend on the provider's tokenizer, threshold, routing and expiry. [OpenAI prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching)

## Rivet and dsh

| Area | Rivet at be895b8c | Installed dsh |
| --- | --- | --- |
| Blocking budget | Coordinator and worker preflight can pause from monthly usage before step 1. Response accounting can also pause. | `dsh-agent-loop/lib/index.js:737,846,999` advances the turn, prepares the request and streams it without a local spend-cap decision. |
| Usage and cost | Post-response telemetry combines provider usage or an estimate with the cap ledger. Provider-shaped counts reach a single price formula. | The adapter keeps input, output, cache read and cache write counters distinct and emits usage (`dsh-llm-deepseek/lib/index.js:1889–1890,2064–2072`). The loop exposes reported usage with the assistant stream (`dsh-agent-loop/lib/index.js:466–468,916`). The token meter folds durable turn usage in those separate buckets and projects context occupancy separately (`dsh-token-meter/lib/index.js:317–338`). These measurements do not participate in request admission. |
| Prefix and reuse | System text can be stable, but replacing a snapshot can remove early messages from the provider projection. | The runtime projection emits nothing for equal sections and emits a new snapshot when they change (`dsh-agent-loop/lib/index.js:338–353,860`). System projection keeps matching content and request headers record changes or a new series (`268–286,1040–1054`). Stable history does not have to be rewritten for an ordinary runtime-context update. |

## What changed

- Removed the coordinator, archive-query and worker spend preflights, the response-time pause, cap settings and overrides, the Raise cap row action, and the spend notification action. The network pause still uses the original notification ID and cancels it on resume. Ordinary user, timeout, network and approval paths retain their run-control behavior.
- The gate's callers were in `ChatViewModel` and `WorkerRunner` through `ChatSupervisorServices`. Its state readers were the session projection, the interrupted row, Agent settings and the notification raise channel in `PersistentProcessService`, `AgentRunControl` and `SessionRunRegistry`. Those paths no longer read caps or a spend-pause flag. The worker, command, journal and checkpoint lifecycle paths still run.
- Kept run and monthly accounting and the optional price input. The live amount is labeled as an estimate. The ledger uses separate cold input, cache reads, cache writes and output, respecting provider counter boundaries. A provider's reported total wins over a fallback sum. The Responses adapter now retains its cache and reasoning breakdown. Accounting errors do not interrupt the reply. Per-run accounting IDs follow their owning session.
- Kept the historical journal spelling `Budget` readable. An obsolete zero-step pause without tool receipts does not surface a cap-related recovery row. A previously paused run with recorded work retains ordinary recovery and its receipts. The current build cannot create a spend pause.
- Moved the current live snapshots next to the current user message. Completed conversation and immutable context stay in wire order. The newest snapshot still wins for each scope, so stale facts do not pile up. Archive evidence remains at the current user boundary. Compaction and meaningful tool or system changes can still establish a new prefix.

### Budget test changes

| Previous coverage | Replacement or reason |
| --- | --- |
| `ChatViewModelTest.aProviderThatOmitsUsageStillPausesAtTheSpendCap` | Keeps the missing-usage estimate and verifies that a reply completes with a legacy low cap in preferences. The two new full-send tests separately exercise an exhausted default month in fresh and existing chats. |
| `RunSpendLedgerTest.unpricedModelWarnsAndAnEnabledUsdCapFallsBackToTokens` | An unpriced response still records its token count and gives an honest price status. The fallback cap is gone. |
| `RunSpendLedgerTest.coordinatorAndWorkersSumIntoRunTotalAndSingleFirePause` | Keeps the concurrent aggregation assertion and records a subsequent request above the former default. Pause and raise assertions belonged to the removed gate. |
| `RunSpendLedgerTest.localModelsRecordNoSpendAndPreserveCloudLabelWhenMixed`, `localEndpointTokensAreRecordedAndFireTokenCaps` | Keeps mixed dollar and local-token accounting. The latter now verifies that totals continue beyond the old token gate. |
| `SpendGuardTest.knownAndUnknownPricingDegradeHonestly`, `omittedUsageFallsBackToALabelledTextEstimate` | Preserved as accounting tests. The estimator still provides a labeled fallback. |
| `SpendGuardTest.capsPauseAtTheCapAndAreRaiseable`, `localRunsNeverSpendAndTokenCapsWorkWithoutPrices` | Removed the cap evaluator and latch assertions with the mechanism. Local accounting remains in `RunSpendLedgerTest`. Added cost tests for OpenAI, Anthropic and Gemini counter conventions. |
| `SpendStoreTest.freshCapsAreOnAndAnExplicitOptOutSurvives`, `capsAndMonthlyLedgerPersist` | Cap round trips are obsolete. Retains optional price, monthly totals, endpoint classification and precision tests. |
| `RunJournalTest.stateMachineOnlyMovesForwardLegally` and transcript-scroll fixtures | The state machine uses a user pause. A separate test loads the old serialized spend pause with its receipts. Scroll fixtures no longer pass the deleted Raise cap callback. |

## Before and after

The same two projections produced 7,275 and 7,386 bytes with estimated request sizes of 2,756 and 2,833 tokens on either revision. The matching prefix grew from **1,101 to 7,119 bytes**. The second request's suffix after that exact prefix fell from 6,285 to 267 bytes. All six completed exchanges stayed byte-identical. The current goal changed only after the frozen part. These are wire bytes and local estimates. Providers report actual cached tokens independently.

The inclusive OpenAI fixture with 1,200 total tokens now estimates **$0.00252** at the test rates, compared with **$0.00436** on the parent formula. The difference is the previously duplicated cached-input and reasoning buckets. Anthropic cache reads and writes are counted separately. Gemini's separate thought tokens are included in output. Existing model and fallback rate assumptions are still estimates.

| JiTTest | be895b8c | Branch |
| --- | --- | --- |
| `exhaustedMonthDoesNotInterruptFirstSend` | Red. Zero requests and the spend pause at step zero. | Green. One request, saved reply, no interruption or recovery notice. |
| `exhaustedMonthDoesNotInterruptAnExistingConversation` | Red. Zero requests and the same pause with saved history. | Green. One request, saved reply in that conversation, no interruption or recovery notice. |
| `changingLiveGoalKeepsTheCompletedHistoryAtTheSameWirePrefix` | Red. The old goal snapshot breaks the prefix before the completed history. | Green. The system and completed exchanges match byte for byte. |

The missing-usage send also completes and records an estimate. The release-mode AgentLoop DEX check passed again with 16 registers at the entry point and a peak of 49.

## Local verification

- `ec0416d1` records the parent reproduction. `3882872b` removes the gate and changes the run accounting and prompt projection. `f11d1f44` updates the journal fixture to expect the retained user-pause wording. `62e9dd3e` gives the existing folder restoration test the project readiness wait used by the other SAF tests.
- The three JiTTests and the missing-usage send passed in isolation. All 19 targeted accounting and journal tests, both terminal JVM tests, and all 100 Python checks passed.
- The final full app JVM run passed all 1,942 tests. It ran in a single JUnit/Robolectric process. Earlier runs exposed a stale journal assertion and two timing-sensitive tests. The journal wording and folder readiness fixtures were corrected. The title-cleanup test passed in the final run with its original assertions.

### Honest gaps

The phone's original month totals and configured thresholds were unavailable. The test reproduces the exact behavior with the default monthly token ceiling. Prefix and price tests use local fixtures. Live cache-hit rates and invoices depend on the provider, endpoint and account. **The owner's phone is the acceptance check.** A new-chat send and an old-chat send must complete without the spend interruption.

# AgentLoop verification on Android

## Root cause

On the owner's phone, sendfix2 at `27fcf98b` reports `java.lang.VerifyError` in `AgentLoop.run` at DEX PC `0x2C82`. The APK embeds revision `27fcf98b7d4d1f4b73c832ea93bc05cd768475aa` and its marker names D8 8.9.35 in release mode with min API 26. `classes2.dex` contains the method with 285 registers, 8 input registers, and 27,550 code units. Its first instructions read the incoming continuation from `v284` with `move-object/from16`. At `0x2C82` it uses the scalar `move/from16 v10, v284`. The next loop instructions treat `v10` as the integer collection index. ART knows that `v284` still contains a `Continuation` reference on that path. Its scalar move verification rejects that type. [ART method verifier](https://android.googlesource.com/platform/art/%2B/master/runtime/verifier/method_verifier.cc)

The instructions around that PC match the success-path `response.toolCalls.mapIndexed` in `AgentLoop.kt:372–383` at `27fcf98b`. The Kotlin JVM output initializes the collection index with `iconst_0; istore 33` and increments it with `iinc 33, 1`. Running that JVM class through the exact D8 8.9.35 embedded in the AGP 8.9.2 builder reproduced the same 285 registers and the same malformed instruction at the same PC. The earlier final APK at `2d871be` and sendfix APK at `7840a9fd` both contain the same invalid move at `0x2C82`. This places the demonstrated failure in DEX generation and confirms that the bad instruction predates round 1's fix. JVM tests run the original JVM bytecode and cannot verify the resulting DEX.

## Research and design

- Kotlin lowers suspend functions to continuation-passing form and persists locals across suspension points in a state machine. The Rivet build uses Kotlin 2.1.10. `AgentLoop.run` combines a long-lived transcript, retry state, mutation provenance, nested inline collection operators and callbacks in one suspension-heavy method. The emitted DEX exceeds the 256-register operand range used by common DEX instructions, though DEX legally supports higher registers via wider encodings. That register pressure gives D8 more opportunities to reuse incoming argument slots. Compiler or shrinker changes could affect allocation, but the reproduction uses ordinary D8 with minification disabled. A historical Kotlin coroutine VerifyError report involved Android compilation and toolchain-dependent behavior, with different versions and symptoms. [Kotlin coroutine lowering](https://kotlinlang.org/spec/asynchronous-programming-with-coroutines.html), [DEX instruction encodings](https://source.android.com/docs/core/runtime/dalvik-bytecode), [kotlinx.coroutines issue #2041](https://github.com/Kotlin/kotlinx.coroutines/issues/2041)
- The successful-response `mapIndexed` entered in `b533c2b2` to normalize invalid calls. The six explicit arguments to `run` already existed by `e7929f0f`, before the `cea6b307` parallel-build merge, and remain in `7840a9fd` and `27fcf98b`. The method ran from lines 76 to 648 at `7840a9fd` and 77 to 652 at `27fcf98b`. Round 3's optional-context guard added little source; the register-intensive loop predates it. The first device report with a captured throwable is sendfix2. The earlier reports cannot establish when this DEX failure first appeared.
- dsh's installed `dsh-agent-loop/lib/index.js` keeps turn, step and cancellation state on the agent's running phase. `turn` at line 737 drives `preStep` and `step`. `step` at line 846 handles the model step and delegates preparation to `prepareRequest` at line 999. Rivet can apply that structure with a per-turn object and separate suspension boundaries for orchestration, context preparation, requesting the model and executing tools. Keep the public `run` API as a small adapter. Move call-ID normalization into a regular helper. This reduces the variables that can occupy one coroutine frame and removes the demonstrated interaction between the inline index loop and the incoming continuation. A DEX check should guard the shape directly.

## Structural fix and DEX verification

In `458d3439`, `AgentLoop.run` creates a `Turn` and delegates to it. The turn owns its counters, messages, callbacks, tool receipts and mutation tracking. Separate suspend methods prepare a step, request and retry, recover partial replies, and handle the response. `ToolBatch` owns result ordering and executes one call at a time. Approval, journaling and execution remain in their existing order. Normalization runs in a regular method outside the suspend state machine.

| DEX input | `AgentLoop.run` | Peak across AgentLoop classes | Register check |
| --- | --- | --- | --- |
| Shipped sendfix2 APK and a release-mode D8 8.9.35 reproduction from its JVM class | 285 registers and 27,550 code units in the shipped APK | 285 | Fails |
| Refactored AgentLoop classes through the same D8 version with `--release --min-api 26` | 16 registers and 17 code units | 49 | Passes |

The new `Turn.run` uses 8 registers. `Turn.step` uses 15, `ToolBatch.executeCall` uses 31, and `ToolBatch.executePrepared` uses 30. The register checker guards the known high-register shape across the class and its generated nested classes. It accepts a DEX file or an existing APK.

```sh
python3 scripts/verify_agent_loop_dex.py \
  --dexdump "$ANDROID_SDK_ROOT/build-tools/35.0.0/dexdump" path/to/classes.dex
```

The local check used a release-mode DEX of the refactored classes. Android's verifier still needs to load the full installed build. This environment has no connected Android device or KVM. The standalone ART smoke stopped during runtime initialization, before loading Rivet. For the device check, run the script on the final APK, then send a prompt from a new conversation on the owner's phone and confirm that a reply arrives and survives reopening. **The owner's phone is the acceptance check.**

## Local test results

- The full app JVM suite ran 1,938 tests. The only failure was `ChatViewModelTest.eachProjectKeepsItsOwnBrowserSession`. The test can observe the newly published project state before the view model switches its browser reference, and it does not call `AgentLoop`. It passed three isolated retries on `27fcf98b` and three on the refactor. The JVM suite used Kotlin, JUnit and cached Robolectric dependencies.
- All 100 Python checks, both terminal JVM tests, and the native process-owner test passed.

# Send refusal and conversation directories

## Root cause on 7840a9fd

### Continuation findings

**Exact generic refusal reproduced with a separate setup failure.** `ChatScreen.kt:438–459` calls `ChatViewModel.send`. After accepting the prompt at `ChatViewModel.kt:1179–1220`, `startTurn` dispatches `startTurnNow` at 2176–2195. Inside its setup `try`, `clientFactory(snapshot.config, snapshot.apiKey)` at 2243 throws the test's `IllegalStateException("Provider client could not be initialized")`. Provider construction occurs before the folder lookup at 2264–2267. The outer catch at 3115–3122 sees `requestStarted == false`, logs the class and message, and publishes the exact banner without either detail or a tap action. `providerSetupRefusalOffersErrorDetailsAfterFolderGrantLoss` exercises this boundary with a revoked grant and a fault injected at the client factory. This proves a way to reproduce the exact refusal and the diagnostic defect. It does not identify the throwable on the phone.

**The global directory also blocks a full send with a dead chat grant.** `WorkspaceSelection.select` commits the other tree to `workspace/tree` at `WorkspaceSelection.kt:86–95`. `loadProject` restores that global tree and publishes its identity at `ChatViewModel.kt:879–889`, even when the active conversation is bound to a different, revoked tree. `projectBindingState` compares the two IDs at `ProjectBinding.kt:13–18`. `ChatViewModel.send` returns false at 1171–1175 before accepting the prompt or reaching the provider. `deadFolderChatSendsWithAnotherFolderInTheLegacyPreference` tests this exact sequence and requires both provider delivery and a durable reply. This is a direct consequence of the same global-selection model that replaces the conversation during folder selection. It produces the explicit project-mismatch message. The generic refusal reproduced above comes from a separate catch.

**Device evidence gap.** There was no device attached to ADB and the available logs did not contain either refusal. A revoked grant by itself still goes through `turnSupport("project access")` and sends on the delivered revision, as the new- and old-conversation controls below show. Attributing either device refusal to client construction, the global mismatch, or another specific throwing expression would require the throwable from a failing tap.

**Optional project context can reach the exact refusal.** After an accepted send, `ChatViewModel.kt:2850–2852` enters `AgentLoop.run`. `AgentLoop.kt:221` refreshes project context before the first request. In the callback at `ChatViewModel.kt:2834–2844`, `turnSupport("context capacity") { canSaveTurn(candidate + events, 0) } == false` lets a failed check through because the fence converts a throwable to null. `AgentLoop.kt:207` then evaluates `!canPersistToolOutput(messages + events, 0)` again, through the unguarded `canSaveTurn` at `ChatViewModel.kt:2779–2781`. A thrown `LinkageError` escapes the inner Exception handler and shows the generic start refusal at 3115–3122. A false result returns `SessionLimit` before dispatch even though the events are optional. `optionalProjectContextStorageFailureStillSends` refreshes a real document tree's AGENTS.md between reads and injects the Error into the store's capacity method only for the refreshed event. This sequence requires a readable tree at context refresh and cannot explain the isolated dead-grant reproduction.

The delivered APK's embedded Git revision is `7840a9fd7bd448e5972bd79e22b8b1de9198679e`. The screenshots identify the catch and show that the two taps were accepted. They contain no throwable. I could not reproduce that catch with revoked grants, and there was no connected phone or logcat from either failing tap.

| Reported case | Source path on the delivered revision |
| --- | --- |
| New session, picked folder, two saved prompts | `ChatScreen.kt:438–459` calls `ChatViewModel.send`. `ChatViewModel.kt:1179–1220` appends the user message and calls `startTurn`. Lines 2176–2195 dispatch to `startTurnNow` and lines 2229–2243 enter the setup catch and construct the client. Lines 2261–2267 resolve the tree and check `candidate?.takeIf { it.stat(WorkspacePath.ROOT).directory }`. A dead grant either produces `WorkspaceFailure(PERMISSION)` through `SafWorkspace.kt:35–37,43,606–612` or loses access during the provider query. The exception is inside `turnSupport` at 2264, whose Throwable arm at 2204–2206 returns null. The turn prepares without project instructions, mirror or journal at 2276–2325. A revoked grant alone reached `client.streamAgent` at 2648 and saved the reply in the first-turn reproduction. |
| Old conversation with lost access | `ProjectBinding.kt:13–18` evaluates the stored binding and accessible project. `accessibleProjectId == null` yields `AccessLost`, which `ChatScreen.kt:363–366` renders as the grey notice. The checks at `ChatViewModel.kt:1171–1175,2217–2222` only decline on `Mismatch`. The accepted turn follows the same path as the first send. The stored URI is passed to `WorkspaceSelection.openTree` at 2265, where `WorkspaceSelection.kt:123–127` tries a readable grant by exact URI and then by document identity. When both are missing, the stat throws the same `WorkspaceFailure(PERMISSION)` and the same support boundary returns null. The revoked-grant old-chat reproduction reached the provider and saved the reply with its previous transcript and original binding. |
| Exact start-refusal banner | `ChatViewModel.kt:3115–3122` catches a non-cancellation throwable that escaped the narrower setup and run handlers. The exact selector is `if (requestStarted) ... else "Rivet couldn't start this request. Try again."`; the flag is initialized false at 2233 and set just before streaming at 2647. The catch logs `e.javaClass.name` and `e.message` and publishes only the banner. The throwable on either reported tap remains unknown. |

The dead-grant theory is insufficient for both reports. The red/green experiment used an existing document provider and revoked its persisted read and write permission while leaving the document root intact. Both new tests passed on the delivered revision. The previous moved-root test covers a different failure where the grant survives and the document disappears. Android documents that persisted grants can outlive the original document. [Android Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions)

Round 2's project access, instruction read, previous journal save and checkpoint backend paths all catch the corresponding failures. Run checkpoint gate construction also falls under `turnSupport` through `startRun` at 2314–2316 and 1724–1726, and under the turn Undo setup at 2327–2330. Its constructor at `RunCheckpointGate.kt:106–153` builds in-memory state. There is no grant I/O there. If either device refusal followed the dead-grant path, an additional failure escaped a different boundary. The screenshots cannot name that operation.

### The folder picker has a separate, reproducible cause

`WorkspaceSelection.select` writes the single `workspace/tree` preference at `WorkspaceSelection.kt:86–95`. `ChatViewModel.kt:778,879–895` restores it independently of the stored chat. Lines 3872–3906 combine that viewed project with the target chat's binding. `ProjectBinding.kt:16–18` can then display the mismatch for a valid chat, and the two Send guards above can decline with the explicit mismatch message. The owner's successful mismatch-screen send is consistent with a banner evaluated from earlier UI state or with a state change before dispatch. A mismatch that remains true at dispatch cannot produce the pictured generic refusal. The stored chat row itself is preserved on project selection. The UI offers a new conversation at `ProjectsScreen.kt:72–79,123–134`, and `ChatViewModel.kt:1019–1040` creates one whenever the chosen folder differs. `changingTheFolderKeepsTheConversationAndItsTranscript` is red on `7840a9fd`: the active conversation ID changes after selecting the second folder.

The global selection explains the directory defect and can independently stop a Send through the mismatch checks. It has no demonstrated causal link to the two generic refusals.

## Fix commits

- `7482e0b6` attaches the throwable class and message to an unexpected request error. Tapping the banner or Details opens a dialog. Copy places the diagnostic on the clipboard as plain text. Registered credential values and the active API key are redacted.
- `e9ee83f3` gives optional coordinator context a single storage admission check. An unsuccessful check drops the refresh and lets the request continue. Tool-result admission keeps its existing durability checks. Browser and phone tool construction also have independent failure boundaries.
- `55dea788` saves a folder change on the current conversation row. It uses the stored binding on startup and navigation and removes the global send mismatch and implicit adoption paths. A new conversation can inherit the current chat's folder at creation. Future picks affect only their owning conversation. A running turn uses the folder it captured, including for its command and preview callbacks. The next turn uses the new binding. Granted-folder paths continue to work across folders.
- `32908cad` updates existing fixtures to model saved conversation bindings. Their approval, mutation, partial sync, storage-limit, and concurrent-turn checks still exercise the original behavior.
- `a7aa1d11` makes the existing compaction test wait for the saved result to be published. A check for idle state alone could read the old projection and an empty summary before the compaction result arrived.

## JiTTests

| Test in `ChatViewModelTest` | Baseline `7840a9fd` | Branch assertion |
| --- | --- | --- |
| `changingTheFolderKeepsTheConversationAndItsTranscript` | Red. Choosing a new folder changed the conversation ID. | The ID and transcript are preserved and the new binding is saved. |
| `deadFolderChatSendsWithAnotherFolderInTheLegacyPreference` | Red. Send declined with a project-mismatch error. | The provider receives `hey` and the original conversation stores the reply and its prior history. |
| `unboundConversationSendsWithoutAdoptingAnotherFolder` | Red. A folder from the legacy preference appeared on the unbound chat. | The turn sends and saves the reply with a null binding. |
| `commandAvailabilityFollowsTheRunningChatWhenTheViewedChatHasNoFolder` | Red. The command gate returned `workspace_unavailable`. | A running chat retains access to its captured project. |
| `changingFolderDuringSendKeepsTheCurrentTurnAndMovesTheNextTurn` | Red. Selecting the second folder switched to another conversation while the first request was held. | The first request uses the first directory. The next request uses the replacement. Both replies are saved under the same conversation ID. |
| `optionalProjectContextStorageFailureStillSends` | Red. The injected `LinkageError` produced the exact generic refusal. | The provider receives `hey` and the reply is saved after the refreshed context is dropped. |
| `providerSetupRefusalOffersErrorDetailsAfterFolderGrantLoss` | Red. The refusal had a null action. | The banner has the details action and the state contains the actual exception class and message. |
| `firstSendStillReachesProviderAfterTheFolderGrantIsRevoked` and `oldChatStillSendsAndSavesTheReplyAfterTheFolderGrantIsRevoked` | Green controls. Revocation alone allows the turn. | Both requests reach the provider and the replies are saved in their original conversations. |

The baseline run used production classes for `7840a9fd` with the regression sources. The diagnostics test checked the missing action on the baseline. It also checks the new detail value on the branch.

## Verification

- All seven regressions marked red above passed on the branch. Both revoked-grant controls passed on both revisions.
- The final targeted run passed 384 JVM tests using the compiled application sources and cached Robolectric dependencies. All 100 Python checks passed.

## Honest gaps

- The owner's device remains the acceptance check. The two original throwables are unavailable. The injected setup failures establish reachable boundaries and reproduce the copy of the generic banner under test. Both revoked-grant controls rule out revocation alone as a sufficient trigger in the test environment.
- The refusal detail is tested through the real view-model send path. The dialog tap and system clipboard still need a phone check. The provider assertions use a test client and real Android test persistence.
- A folder change or reply can remain in memory when app-private storage cannot save it. Persistence after restart requires writable SQLite storage. Android grants can still be revoked independently of the saved chat binding.

<details>
<summary>Previous send investigation and earlier work</summary>

## Send setup and old conversations

## Pre-provider census at 5ca61af3

The owner's build at `45acc84c` and the requested parent have identical send-path code. The intervening commit changes launcher resources.

| Exit or failure boundary | Condition |
| --- | --- |
| ChatScreen.kt:438–459, 2027 and ChatViewModel.kt:1119–1165 | The UI prevents submission while loading the conversation/project, undoing, recovering files, streaming, or importing an attachment. Ordinary local chat without a working folder can also be disabled by the composer predicate. The VM declines empty input, imports, a busy or unready owner, and the two-run limit (2091–2098). A finishing turn defers Send and drops the deferred submission if the view switches first (1122–1130). Built-in and unknown slash commands are handled locally. |
| ChatViewModel.kt:1170–1211, 2105–2186 and 2193–2203 | Composer and run registration happen outside the setup fence. Inbox/attachment construction or an unchecked runtime failure can escape there. A concurrent or already queued owner can return, a local turn can be queued, and Stop can cancel setup. The second slot check can fail after optimistic acceptance. The local-provider probe catches load failures and falls back to the local queue. |
| ChatViewModel.kt:2214–2223, RuntimeController.kt:912–919, ManagedProcesses.kt:411–438 and PersistentProcessService.kt:31–84 | The pool load catches ordinary exceptions. Foreground startup catches ordinary Android rejection, including background launch restrictions, inside ManagedProcesses. Errors in registration or service dispatch can escape into setup. Service creation/promotion runs separately on the main thread. Android can kill the process if a started foreground service misses its promotion deadline. |
| ChatViewModel.kt:2224–2248 and CodingSessions.kt:115–125 | A pending tool-call tail forces transcript recovery. A failed load or a tail still awaiting results refuses the send. Failed storage reads, incomplete tool receipts, and interrupted prior runs can reach this path. |
| ChatViewModel.kt:2250–2255, 3476–3498 and ProviderRuntimeSource.kt:72–105 | A missing or unusable provider configuration stops before dispatch. Settings reads can throw. A client construction failure also exits via the outer catch at 2530. |
| ChatViewModel.kt:2256–2320 and ProjectBinding.kt:9–16 | A stored tree URI or SAF root stat can fail on a revoked, moved, or inaccessible tree. A non-null stored ID and a different viewed ID trigger mismatch. Both guards roll back the accepted bubble and skip its save. The local model capability guard does the same for a local model that cannot use project tools. Browser scope construction/binding happens before these checks and can throw. |
| ChatViewModel.kt:2322–2349, 1672–1713 and 1754–1763 | Project instructions, observed path parsing, and skill discovery access SAF before dispatch. Run setup builds a journal, closes an interrupted run, recovers worker state, writes the new record, updates preferences/spend state, and registers run status. The initial journal write only catches Exception. The prior-run journal save is unguarded. JVM Errors, app-private storage errors and project-copy failures can escape through these sites. |
| RuntimeController.kt:530–537, 938–943, WorkspaceMirror.kt:96–108, 441–473, 562–587, RunCheckpointStore.kt:67–95, 330 and RunCheckpointGate.kt:155–188, 588–598 | Run checkpoint startup opens the SAF mirror, recursively materializes and compares the selected tree, then scans, hashes, snapshots Git and copies delta files. Missing grants, vanished files, duplicates, storage pressure, atomic-move failures, dirty worktrees, file-count limits and JVM Errors are possible. The existing gate absorbs Throwable from the backend and the history callback, so those failures alone cannot explain the reported setup banner. Gate construction and the surrounding run and turn initialization are outside its backend fence. |
| ChatViewModel.kt:2350–2530 and ChatSupervisorServices.kt:133–149 | Project goal/memory, toolchain, provider catalog, granted-folder storage, browser tools, and worker recovery participate in setup. Ordinary SAF errors are handled in portions of this path. A thrown catalog/grant read or optional tool/supervisor setup failure can still reach the outer catch. |
| ChatViewModel.kt:2532–2587 | The title claim catches Exception only. Archive-tail reads, recalls, secret reads and the storage-cap estimate can throw. Recall can make its own provider request or satisfy a supported recall locally. Failed storage-pressure compaction returns before the main request. |
| ChatViewModel.kt:2588–2645 and CodingSessions.kt:132–173 | Initial transcript persistence can fail from a size limit, stale or invalid event prefix, a pending tool call, a competing workspace bind, or SQLite/I/O failure. The cap path erases the optimistic row. Other save failures refuse dispatch and only attempt to keep the prompt in cleanup. Run history refresh, state publication and undo initialization also precede dispatch. |
| ChatViewModel.kt:2655–2674, 2805–2807, 2839–2905 and AgentLoop.kt:197–248 | Browser run entry, per-step project refresh, context event validation and persistence, compaction and request materialization still precede the first stream. Optional context can stop the loop at a storage or context limit. Local models also have a strict context capacity. Spend caps can pause before a request and cancellation can stop at suspension points. |
| ChatViewModel.kt:2997–3186, 2105–2135 and 3191–3237 | Exceptions in the inner loop enter its specialized failure handlers. Other Throwables enter the setup banner at 3141. The outer launch fence catches cleanup failures after the inner finally. Title generation starts after the reply in a separate coroutine, where an Error can escape the title-only Exception handler. |

## Reproduced failures

### First send in an existing project

The exact throwable on the owner's phone is still unknown. The banner shows that control reached the outer setup catch. The mirror and checkpoint backend are already inside a Throwable fence at this base, so a failure isolated to those operations cannot produce that banner.

One reproduced path goes through the same SAF tree as the mirror and escapes through a separate read. Reading project AGENTS.md in `ChatViewModel.kt:2329` reaches `ProjectInstructions.kt:52` and `SafWorkspace.kt:95,606–616`. Those calls preserve JVM Errors. The parent turns that escape into the reported setup banner before constructing the main request. The integration test reopens existing SQLite data and a retained document tree. Its injected SAF Error models a failure at the app's read boundary. It makes the instruction read throw an Error, creates a directory with 5,001 entries so the real mirror hits the SAF listing limit, and forces a checkpoint backend Error. The mirror limit comes from `SafWorkspace.kt:519–524` through `WorkspaceMirror.kt:562–587`. The provider receives the original prompt and the reply is saved when all three failures occur on one turn.

Another reachable refusal has a concrete storage reproducer. `ChatViewModel.kt:1680` writes a recovered run's stop record before starting a new run. `RunJournal.kt:223–229` must write the app-private record first. A file occupying its expected directory makes `DirectoryRunStorage` throw an IOException at `RunJournal.kt:182`. A successful earlier read of the recovered run does not prepare the later write or guarantee available storage, so continuing an existing project could hit the setup catch before dispatch.

Foreground-service startup also registers the turn token before entering the Android service call at `ManagedProcesses.kt:411–438`. An Error in dispatch previously escaped and left the caller without the token to release. The change preserves the token and lets the in-process turn continue.

### Old bound conversations

- An old non-null binding can outlive its document root. With a valid recorded URI and a moved or unavailable tree, `ChatViewModel.kt:2258–2307` fails SAF access, removes the accepted row, and skips persistence. Persisting an Android URI grant does not keep the underlying document in place. The regression test creates the bound conversation while the grant works, removes the provider's old root, then starts a new VM against the existing database. The old conversation now sends in text mode and keeps its binding. [Android Storage Access Framework documentation](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions)
- Different encodings of the same tree document ID previously compared as different strings at `ProjectBinding.kt:14–15`. `SafWorkspace.kt:35–37` requires an exact persisted grant. A re-picked grant can therefore be usable through the viewed URI even when the stored spelling fails validation. The regression uses a non-null historical binding and a newly granted spelling for the same authority and decoded document ID. A different authority or document ID remains a different project. Folder display names carry no identity.
- `ChatViewModel.kt:3880–3896` took its active-owner decision before suspending for visible messages, usage, and turn durations. Reopening the selected session could save and publish an old result after Send accepted a new user message. A deterministic test pauses the reload with that old page in hand, accepts Send, then resumes the load while provider setup is held. The reload now checks for the live owner immediately before publishing.
- `ChatViewModel.kt:2589–2610` refused on the initial transcript write and explicitly removed the row on a size exception. The later failure path at 3452–3472 could also replace the visible transcript with an older SQLite page. A regression uses a SQLite trigger to fail the initial insert and removes it when the request reaches the provider. The response save retries the full prefix and leaves the complete transcript.
- The parent already addressed a NULL workspace binding. These reproduced old-chat paths also occur with a stored binding or with a transcript that is being loaded. A true mismatch is checked before acceptance, so the error is shown and the composer retains its draft.

Android schedules service creation and promotion separately from the coroutine. The in-process fault tests cover synchronous service dispatch. Platform-level promotion deadlines require Android runtime verification. [Android foreground service troubleshooting](https://developer.android.com/develop/background-work/services/fgs/troubleshooting#foreground-service-exceptions)

## Changes

- `a354c848` makes foreground dispatch, project and browser preparation, journal and checkpoint setup, context enrichment, and transcript writes degrade independently in `ChatViewModel.kt`. The final catch logs the throwable class and message. A failed initial save keeps the prompt in memory and retries the full transcript when the reply arrives. Titling remains best effort. `ManagedProcesses.kt` returns the in-process token even if Android service dispatch throws.
- The same commit resolves equivalent SAF grants in `WorkspaceSelection.kt` and `ProjectBinding.kt`. `TurnRunContext.kt` and `RuntimeController.kt` route worktree tools through the resolved grant for that turn. `ChatScreen.kt` allows ordinary text submission when project tools are unavailable. The test fixtures are in `ChatViewModelTest.kt` and `TestDocumentsProvider.kt`.
- `8f3c827a` checks for the live owner after the database and SAF reads in `ChatViewModel.kt`, preserves the live transcript, and avoids recovery writes against an already running conversation. `ChatViewModelTest.kt` controls the reload and provider continuations to prove the ordering.
- `719c2637` checks for the exact user prompt in the provider request. A successful retry of the optional instruction read can add a context message with the same provider wire role.

## JiTTests

All methods below are in `ChatViewModelTest`. The parent run compiled the application from `5ca61af3` and used the regression test sources against those classes.

| Test | Failure on `5ca61af3` | Branch assertion |
| --- | --- | --- |
| `upgradedProjectFirstSendSurvivesSafSetupMirrorAndCheckpointFailures` | The SAF read surfaced the reported setup banner. | The actual mirror returned `materialize_failed`, the checkpoint backend threw a `LinkageError`, and the provider received `hey`. SQLite held the reply and the other chat's original transcript. |
| `continuingAnUpdatedProjectSurvivesFailureToCloseItsPreviousRunJournal` | The journal write surfaced the setup banner. | The provider received the new request, and the reply was saved despite the unusable journal directory. |
| `foregroundServiceDispatchErrorStillReturnsAReleasableTurnToken` | The dispatch `LinkageError` escaped. | The caller received and released the registered token. |
| `repickedGrantForTheSameDocumentTreeStillSendsFromAnOldBoundConversation` | The exact grant-string check reported lost access. | The request used the equivalent granted tree and saved the reply in the original session. |
| `oldBoundConversationStillSendsWhenItsFolderWasMoved` | The old root caused refusal and prompt rollback. | The request continued without project files and kept the original stored binding. |
| `reopeningTheSelectedConversationCannotPublishAnOlderTranscriptOverSend` | The paused reload published the old page over the accepted row. | The new row stayed visible during the reload. The prompt and reply were each saved once. |
| `initialSqliteWriteFailureStillSendsAndPersistsTheReplyWhenStorageRecovers` | The failed initial insert refused the turn. | The provider received the prompt, and the later save included the prompt, reply, and existing history. |
| `legacyConversationSendsAndAdoptsTheSelectedProjectWhenSaved` | A genuine mismatch returned success from Send and then rolled back its accepted row. | The mismatched Send declined before acceptance and reported the binding error. The unbound case still sent and adopted the project. |

## Local verification

- JiTTests across the two revisions using the final test source. **8 failed on `5ca61af3` for the reasons listed above. 8 passed on `fix/send-root`.**
- **1,930 distinct app JVM tests passed** using the cached Kotlin compiler and direct JUnit/Robolectric. `ChatViewModelTest` finished at **82 passed, 0 failed**. The other 323 suites ran 1,848 tests. The first invocation passed 1,805. Its 43 failures came from absent Gradle Android test configuration, a missing Espresso matcher dependency, and the updater test's working directory. The retry included all affected suites with the cached Android manifest and resources, Hamcrest Library 1.3, and the app working directory. **51 passed, 0 failed** on that retry, including all 43 initial failures.
- **100 Python checks passed** with `python3 -m unittest discover -s scripts -p 'test_*.py'`. The terminal emulator's **2 ByteQueue JVM tests** and **1 native process-owner test** passed. `git diff --check` passed.
- Gradle's `testDebugUnitTest` stopped before running tests with `Could not receive a message from the daemon`, including a retry with one worker, a smaller heap, and instrumentation disabled. Direct compilation and JUnit supplied the local results above. CI is pending.
- No device was connected. Updating the installed app on the owner's phone, identifying its exact throwable, and verifying Android foreground-service deadlines remain outside these results. In-memory transcript retention covers a failed write while the session is live. Durability still requires writable conversation storage.

<details>
<summary>Previously recorded work at the base revision</summary>

# Crash-on-send and browser memory

Branch `fix/crash-cap` starts at the shipped head `2d871befdc28c97449a716024daed97f830ed7a4`. Line numbers in the cause paragraphs refer to that revision.

## New chat crashes after send

The reproducible failure is an uncaught JVM `Error` in the run-checkpoint path. A new conversation stores the selected project at creation (`ChatViewModel.kt:3788`). Its first send reaches `startRun` (`ChatViewModel.kt:2336`), which calls the checkpoint gate (`ChatViewModel.kt:1708`). The runtime prepares the project mirror (`RuntimeController.kt:530`) and the store scans and hashes its files, can build a JGit snapshot, and copies files into the delta (`RunCheckpointStore.kt:67`, `:247`, `:330`). All of that runs before the provider request. The gate and turn setup caught `Exception` (`RunCheckpointGate.kt:175`, `ChatViewModel.kt:3121`). The launch had a supervisor but no uncaught exception handler (`SessionRunRegistry.kt:18`, `ChatViewModel.kt:2114`), so a checkpoint `Error` reached the process's uncaught exception path.

**Change in `8f6244a242a13e20b413200c1f2026369a75ac70`.** [RunCheckpointGate.kt](app/src/main/java/com/kaiser/rivet/runtime/RunCheckpointGate.kt#L155) makes checkpoint creation, maintenance, and history refresh optional even when the backend throws an `Error`. A failed mutation checkpoint still allows the mutation and disables Undo for that turn. Cancellation still propagates. [ChatViewModel.kt](app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt#L2105) contains failures from the rest of the turn setup and cleanup and releases the foreground turn token. The JiTTests are in [RunCheckpointGateTest.kt](app/src/test/java/com/kaiser/rivet/runtime/RunCheckpointGateTest.kt#L88) and [ChatViewModelTest.kt](app/src/test/java/com/kaiser/rivet/chat/ChatViewModelTest.kt#L320).

**Device gap.** Fault injection establishes the escape and recovery in the shipped code path. The owner's exact exception and the operation that raised it remain unverified without the device stack or a device reproduction. The app-side boundary handles exceptions the JVM can deliver. Android process termination, such as a system memory kill or foreground-service watchdog, is outside that boundary. The foreground service starts before the project-binding guard (`ChatViewModel.kt:2212`). Automatic titling runs after a completed answer (`ChatViewModel.kt:2966`).

## Old chat's sent bubble disappears

Legacy rows could still have `workspace_id = NULL` after upgrade (`CodingSessions.kt:1309`, `:1318`). With a project selected, the binding rule returned `Mismatch` for those rows (`ProjectBinding.kt:13`). The send guard then removed the optimistic bubble and skipped persistence and provider dispatch (`ChatViewModel.kt:2298`, `:3388`).

**Change in `2cf9999b2f763b34b2e84b66580341166676c1b8`.** [ProjectBinding.kt](app/src/main/java/com/kaiser/rivet/chat/ProjectBinding.kt#L13) treats NULL as unbound. [ChatViewModel.kt](app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt#L2294) resolves the turn's project and keeps the mismatch rollback for an already bound conversation. [CodingSessions.kt](app/src/main/java/com/kaiser/rivet/storage/CodingSessions.kt#L132) adopts the project inside the transcript transaction and refuses a conflicting binding. The JiTTests are in [ChatViewModelTest.kt](app/src/test/java/com/kaiser/rivet/chat/ChatViewModelTest.kt#L366) and [ProjectBindingTest.kt](app/src/test/java/com/kaiser/rivet/chat/ProjectBindingTest.kt).

## Browser memory setting

The shipped governor used a fixed 250 MB ceiling and fixed thresholds for observed memory use (`BrowserGovernor.kt:62`, `:75`, `:81`).

**Change in `45c5d9ac06f96d2e8b71d35c0cc77a3fddcbb9cd`.** [SettingsScreen.kt](app/src/main/java/com/kaiser/rivet/ui/provider/SettingsScreen.kt#L385) offers **250 MB** and **2 GB** under **Browser memory**. [BrowserMemorySettings.kt](app/src/main/java/com/kaiser/rivet/browser/BrowserMemorySettings.kt) saves the choice in SharedPreferences and defaults to 2 GB. [BrowserSession.kt](app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt#L558) reads it when a browser session opens and keeps that choice until the session ends. [BrowserGovernor.kt](app/src/main/java/com/kaiser/rivet/browser/BrowserGovernor.kt#L72) applies the chosen ceiling and scales the observed-use thresholds. Device headroom and the loopback preview exemption still apply. Browser tests cover the default, the selected ceiling, an already open session, and reopening after it ends.

## Verification

| JiTTest | Shipped head `2d871be` | Fixed branch |
| --- | --- | --- |
| First-run checkpoint and new conversation | An injected `OutOfMemoryError` escaped the gate. In the real send flow with a fault-injected backend, the error reached the uncaught coroutine path and the test timed out waiting for the reply. | The first send reached the provider, saved its reply and completed without a run checkpoint. The gate also recovered from injected stack overflow and linkage errors, and preserved cancellation. |
| Checkpoint history and turn Undo | A history-refresh `LinkageError` and a mutation checkpoint `StackOverflowError` each escaped. | History refresh failure left the run available. The mutation proceeded with Undo disabled. |
| Legacy conversation and project mismatch | The binding test returned `Mismatch` for NULL. The send test returned the wrong-project error before dispatch. | The provider got the prompt, the bubble survived, and reopening the record returned the adopted project. A send with a different project selected removed the bubble and made no additional provider call or transcript write. |
| Browser memory | A fresh browser session reported 250 MB with 4 GB of available memory in the test. | A fresh session reported 2 GB. Saving 250 MB made the governor refuse the renderer at that threshold for new sessions. An active session retained its previous choice until it ended. |

- Compiled the complete app Kotlin sources at the shipped head and on the fixed branch with the cached Kotlin 2.1.10 compiler and Android dependencies. Direct JUnit with Robolectric ran **237 tests across 14 suites, all passing**, including checkpoint storage, the browser governor and session, conversation persistence and settings, ChatViewModel, WorkspaceMirror, and conversation titles. The final legacy fixture was also run by itself against both revisions.
- All **100 Python checks** passed with `python3 -m unittest discover -s scripts -p 'test_*.py'`. `git diff --check` passed.
- The Gradle wrapper could not fetch Gradle 8.13 because the HTTPS connection failed. The cached Gradle distribution then failed before running `:app:testDebugUnitTest` with `Could not receive a message from the daemon`. The direct JVM rerun used disk-backed temporary storage after the initial run exhausted the host's 512 MB temporary filesystem.
- The Android device update, the Settings screen on a device, and live renderer memory were outside this local verification.

## Browser governor test fix for CI run 46103865855

The governor starts `ReaderFirst` at 80% of the selected limit and `NoRenderer` at 100%. With the 250 MB option, those thresholds are 200 MB and 250 MB, matching the original thresholds. The two fixtures have enough device headroom for `Normal`, and their observed costs of 229 MB and 260 MB also fall in `Normal` with the 2 GB default. [BrowserGovernor.kt](app/src/main/java/com/kaiser/rivet/browser/BrowserGovernor.kt#L72)

Commit `99b78418` passes `BrowserMemoryLimit.Mb250` explicitly in both suites. That keeps the observed-cost cases on the same limit, where 100 MB stays `Normal` and 229 MB reaches `ReaderFirst`. The 260 MB same-UID renderer sample reaches `NoRenderer` under that limit. All fixture values and assertions are preserved. [BrowserObservedCostTest.kt](app/src/test/java/com/kaiser/rivet/browser/BrowserObservedCostTest.kt), [RendererPssSelectionTest.kt](app/src/test/java/com/kaiser/rivet/browser/RendererPssSelectionTest.kt)

- On `e73e2c7e`, the direct JUnit run reproduced both CI failures across the six tests in the affected suites. The assertions failed in `theV9OwnGrowthPlusHeadroomDropBecomesTheObservedCost` and `aSameUidRendererProcessProvidesTheThirdSignal`.
- After the fix, the direct JUnit/Robolectric run passed all 22 tests across `BrowserObservedCostTest`, `RendererPssSelectionTest`, `BrowserGovernorTest`, `BrowserMemoryGovernorTest`, and `BrowserSessionBudgetSamplingTest`.

### Verification gaps

Local Gradle still failed before running `:app:testDebugUnitTest` with `Could not receive a message from the daemon`. This round verified five browser suites directly. The full suite awaits CI.

---

# Rivet flaw sweep, remainder

Branch `flaw-sweep-2` started from `origin/batch/surface-fix` at
`eb6f4f7840b0ecc37c2ef7266e83a0a13583db46`. The first-sweep merge omitted
`flaw-sweep-inventory.md` from the branch tree; the untracked
`flaw-sweep-inventory.md` in this worktree is the 55-row inventory from
`4a71b97b`.

The inherited branch did not compile. `7a3d5aca` added a `fingerprint` local
to a `WorkspaceMirror` block that already had one. `c2b5a077` renames the
publish-side local. The other changes after the inherited implementation
commits are the test repairs and the one production regression fix listed
below. `:app:compileDebugKotlin` fails on `05e86973` and succeeds on
`c2b5a077`.

The dsh references below name packages and shipped source files under
`~/workspace/dsh-cli/node_modules/@deepseek-ai/`. Existing rows cite the
commit that established the behavior on the starting branch. New rows name
the implementation commit and its immediate parent in the verification
section.

| # | Verdict | Behavior and source evidence | Commit | JiTTest or baseline evidence |
|---|---|---|---|---|
| 1 | COPY | Existing `AgentLoop` advises at 3/5/8 repeated calls and continues after deterministic failures. Matches `dsh-repeat-tool-reminder/src/index.ts:2223–2260`. | `c902cd94` | First-sweep `repeatedIdenticalFailureGetsAdviceAndTurnContinues`. |
| 2 | COPY | Existing loop uses the same advisory path for repeated reads. The unchanged-read turn stop is absent. | `c902cd94` | Repeat advice path and removed unchanged-read counter. |
| 3 | DELETE | Existing loop has no iteration or tool-count ceiling. | `c902cd94` | Base code has no `RunawayGuard` or runaway stop reason. |
| 4 | COPY | Existing tool failures stay correlated results. dsh commits materialized errors in `dsh-tools/src/pipeline.ts:204–225,494–508`. | `c902cd94` | First-sweep `runtimeFailureResultNoLongerEndsTheTurn`. |
| 5 | COPY | Existing refusal policy remains. Fixed one remaining batch defect where a refusal appended placeholder results for siblings that still ran. Each sibling now gets its own result. dsh handles each approval outcome in `dsh-tools/src/pipeline.ts:431–479`. | `b533c2b2` | `policyRefusalDoesNotConsumeTheNextToolResult`. |
| 6 | COPY | Existing Undo failure records a broken checkpoint and lets the mutation run. Session durability remains a separate prerequisite, as in `dsh-session-checkpoint-policy/src/index.ts:64–82`. | `7b044d4b` | First-sweep `checkpointFailureRunsApprovedMutationWithoutUndo`. |
| 7 | PROTECTS | Broken Undo state stays recorded. Undo verification still refuses to overwrite external changes. | `7b044d4b` | Baseline `RunCheckpointGate` and restore checks. |
| 8 | COPY | Empty model steps use the same cancellable retry policy as transient failures. The requests replay the same history and tool receipts. See `dsh-llm/src/retry-policy.ts` and `dsh-llm-retry/src/index.ts:212–237`. | `b533c2b2` | `PostToolCompletionTest`, including six empty attempts and a recovery after a tool receipt. |
| 9 | COPY | Remaining failures finish the run and release the composer. Context-stop results now offer Retry too. Provider preflight failures can continue to the request. dsh appends `turn/end` in `dsh-agent-loop/src/agent.ts:418–428`. | `9ba3f1fb` | `automaticCompactionFailureLeavesTheRequestUsable`, plus cloud preflight integration. |
| 10 | COPY | The coordinator waits for worker results after the model loop goes idle. Completion can resume the model with worker events. Teardown cancels workers before a bounded join. See `dsh-subagent/src/manager.ts:251–282` and `dsh-acp/src/session.ts:482–506`. | `8634ccfa` | `idleWaitDeliversWorkerResultsOnce`, `silentWorkerEndsWithAReasonAndReleasesTheCoordinator`. |
| 11 | COPY | Await uses elapsed time while a worker is waiting for a person. Timeout returns the existing pending-worker result. See `dsh-tool-subagent-control/src/wait-agent.ts:67–119`. | `8634ccfa` | `approvalWaitCountsAgainstTheAwaitBudget`. |
| 12 | COPY | F3 already added 120-second expiry, caller cancellation, queue removal and exact-token grant validation. `AgentLoop` turns expiry and unavailable approval into tool results. See `dsh-user-approval/src/index.ts:242–261,293–333`. | `13f79473` | `AgentApprovalGateTest` expiry and FIFO coverage. |
| 13 | COPY | The UI already disabled submission during recovery. A rejected send now reports why and releases the pending composer submission while retaining the draft. dsh normally queues into `dsh-agent-loop/src/agent.ts:171–178` and `src/inbox.ts:108–112`. | `96a74ba8` | `stopWhilePreparingKeepsTheAcceptedMessageAndStartsNoSecondTurn` checks the refused-send notice. |
| 14 | COPY | Blank or duplicate IDs and over-nested arguments get individual errors. IDs remain unique and a valid sibling still runs. See `dsh-tools/src/pipeline.ts:154–182`. | `b533c2b2` | `malformedCallsGetCorrelatedErrorsWhileTheValidSiblingRuns`. |
| 15 | PROTECTS | Exact workspace identity still cancels the current work before it can dispatch against another project. | `8bbc8e15` | Existing workspace identity checks and cancellation. |
| 16 | DELETE | Startup project restore no longer installs a persisted pending-changes gate. | `7b044d4b` | Startup no longer queries the removed sync blocker. |
| 17 | COPY | Pending paths are reported in command sync data. `commandBlocker` and `backgroundBlocker` check runtime availability and device admission. dsh starts in the real cwd in `dsh-bash-local/src/index.ts:122–133`, with file-local version checks in `dsh-fs-local/src/index.ts:345–359`. | `7b044d4b` | First-sweep `runtimeDiscardChecksExactSelectionAndUnblocksCommandsAndSafTools`. |
| 18 | DELETE | Foreground commands run in the available worktree after attempting sync. A dirty mirror does not refuse the command. | `7b044d4b` | First-sweep pending-change test and foreground call path. |
| 19 | DELETE | Exit outcome and sync warning travel in the same result. `AgentLoop` has no sync-conflict stop classification. | `7b044d4b`, `c902cd94` | `runtimeFailureResultNoLongerEndsTheTurn` and `CommandToolTest`. |
| 20 | DELETE | SAF tools operate directly on the selected documents. The workspace-wide `requireSafCurrent` prerequisite is absent. | `7b044d4b` | First-sweep pending-change test and direct SAF tool paths. |
| 21 | DELETE | A pending path leaves the last complete worktree available to the terminal. | `7b044d4b` | `openTerminal` dirty-worktree fallback at base. |
| 22 | DELETE | Background processes start in the available worktree after attempted sync. | `7b044d4b` | `spawnProcess` no longer rejects pending or failed mirror sync. |
| 23 | COPY | `WorkspaceMirror` publishes a new file by filling and verifying a random SAF sibling, then renaming into an unoccupied destination. Failed publication cleans up the known sibling. See `dsh-atomic-write/src/index.ts:80–92`. Providers without rename retain the legacy receipt path. The first version of this code did not compile; `c2b5a077` names the publish fingerprint apart from the post-create empty-file check. | `7a3d5aca`, `c2b5a077` | `refusedPublishLeavesNoEmptyDestinationOrReceiptAndCanRetry` and legacy receipt tests; the compile result above is the parent-failure proof for `c2b5a077`. |
| 24 | PROTECTS | `WorkspaceMirror.recover` still preserves dirty `previous/` and unverified discard state. | `e5ed3a73` | Existing recovery test explicitly preserves the dirty previous tree. |
| 25 | COPY | Foreground process execution releases `RuntimeController.operations`. Shells can attach to the same worktree while the command runs. Restore and discard still wait for a live worktree writer. dsh controls execution and ordered commits in `dsh-tools/src/batch.ts:186–196`. | `9e9e70d3` | `foregroundTimeoutPromotesTheSameProcessWithoutHoldingTerminalAdmission`. |
| 26 | COPY | Device slot refusal remains tool-local. dsh reports job start failures as results in `dsh-jobs/src/index.ts:73–79,106–114`. | `c902cd94` | Base process registry and tool-local failure handling. |
| 27 | PROTECTS | Thermal admission, low-battery handling and memory enforcement remain. The first sweep removed their turn-stop amplification. | `c902cd94` | `TerminalGovernor` device policy and tool-local result path. |
| 28 | PROTECTS | Background processes still need Android foreground-service admission. | `c902cd94` | Existing `foreground_service_unavailable` result path. |
| 29 | COPY | Cancellation while the current terminal starts settles the pane with a launch error. Stale launches still release their handles. The async start had also overwritten a checkpoint-restore notice; `fc30c329` carries that notice through the start. See `dsh-terminal/src/index.ts:224–227`. | `18695d23`, `fc30c329` | `cancelledLaunchLeavesAnExplicitTerminalError`, `restoreNoticeMarksAReplacedSessionAndClearsOnWrite`. |
| 30 | COPY | A running command can outlast its foreground wait under the same managed process ID. Existing device admission and foreground-service requirements still apply. See `dsh-tool-bash/src/index.ts:345–380`. | `9e9e70d3` | `foregroundTimeoutPromotesTheSameProcessWithoutHoldingTerminalAdmission`. |
| 31 | PROTECTS | Descendant counting, PSS watchdog and process-tree termination remain in place. | `59601da4` and existing governor commits | Existing command tree checks. |
| 32 | COPY | Command streams spill to app-cache files with workspace-owned handles. Existing line paging still works, and byte paging reaches the full stdout and stderr. See `dsh-tool-bash/src/index.ts:94–99,152–169` and `dsh-bash-local/src/index.ts:342–363`. The inherited test file dropped the `assertNotNull` import its own clear test uses; `61d6167d` restores it. | `05e86973`, `61d6167d` | `earlierSpillsRemainReadableAfterMoreThanEightCommandsAndReopening`, `bytePagingCanReadBeyondTheLinePreviewWithoutSplittingUtf8`. |
| 33 | COPY | Terminal close and background exit preserve the sync outcome. Terminal UI names a pending path and `process_output` carries sync fields. Android SAF still requires a mirror for shell access. See `dsh-fs-local/src/index.ts:225–235,269–273`. | `18695d23` | `closingReportsThePathThatCouldNotSync`. |
| 34 | PROTECTS | Discard still requires explicit user action and an exact project identity check. | `7965fa5e`, `7b044d4b` | Existing discard and workspace ownership tests. |
| 35 | DELETE | Full toolchain storage no longer latches preparation as done. Terminal and command results report the condition while the shell remains available. | `1bf08c08` | `fullStorageIsReportedAndPreparationCanRetry`. |
| 36 | DELETE / COPY | The tool deadline no longer discards the reply channel. It returns a pending operation ID that the same chat can poll without resending the command. Termux owns the external process. dsh promotes jobs in `dsh-tool-bash/src/index.ts:361–374`. | `e71dea82` | `lateCallbackCanBeReadWithoutDispatchingTheCommandAgain`. |
| 37 | COPY | Coordinator and worker SQLite event stores keep correlated results above 512 KiB. The threshold triggers compaction. The legacy one-value store retains its serialization bound. See `dsh-compaction-basic/src/region.ts:410–426,500–508`. | `73866fe3` | `longSqliteProjectionKeepsTheCorrelatedReceiptOnRecovery`, `compactsAndAcceptsAnActiveProjectionOver512KiB`. |
| 38 | COPY | Cloud requests continue after failed pressure compaction. A provider overflow still gets one retry when the request got smaller. The two-summarizer lifetime counter is gone. Native local capacity checks remain. See `dsh-compaction-basic/src/index.ts:157–175,213–257` and `src/config.ts:106`. | `9ba3f1fb` | `summaryProviderFailureStillSendsTheMainRequest`, `failedSummaryKeepsFullOriginalHistory`, `cloudProviderGetsTheRequestEvenWhenTheLocalEstimateIsOver`. |
| 39 | DELETE | F3 already uses a durable budget pause with Resume and a one-run cap raise. Unpriced routes use token evidence. Caps are user policy and still apply. | `beecf51d` and existing budget pause code | `RunSpendLedger` and `ChatViewModel` budget pause and resume paths. |
| 40 | COPY | Transient model failures retry with cancellable backoff and valid short HTTP Retry-After delays. See `dsh-llm/src/retry-policy.ts`, `dsh-llm-retry/src/index.ts:212–237` and `dsh-llm-deepseek/src/transport.ts:37–39`. | `b533c2b2` | `transientFailuresRetryBeforeToolDispatchAndHonorRetryAfter`. |
| 41 | COPY | The idle/progress watchdog uses the same timeout retry policy. The 16 MB memory bound still applies. See `dsh-llm-deepseek/src/adapter.ts:68–80`. | `b533c2b2` | The transient retry test includes an SSE progress timeout. |
| 42 | COPY / PROTECTS | Excess capacity and overlapping work return `activation_limit_reached`. The existing phone limits and protected 20-spawn bill boundary stay in effect. See `dsh-subagent/src/activation.ts:23–33`. | `8634ccfa` | `executeSpawnRefusesCapacityUntilTheCallerRetries`, `overlappingWriteScopesAreRefusedEvenWithFreeSlot`. |
| 43 | COPY | Pausing stops admitted work. Refused new work produces no backlog. Recovery can still resume already-admitted workers, including legacy queued records. See `dsh-subagent/src/manager.ts:194–233`. | `8634ccfa` | `pauseKeepsAdmittedWorkersWithoutAddingABacklog`. |
| 44 | PROTECTS | Read-only restrictions and worker file-scope enforcement stay in place. | `f9fac68a`, `64ac43f9` | Existing worker write-policy and shell-scope tests. |
| 45 | COPY | Compacted checkpoints mark omitted history in the stored checkpoint and its model text. The recent tail and canonical history remain available according to the existing retention policy. See `dsh-compaction-basic/src/region.ts:410–426,506` and `dsh-compaction/src/index.ts:92–106`. | `9ba3f1fb` | `trimmingKeepsTheNewestStateAndRecordsTheOmissionAcrossReload`. |
| 46 | COPY | Run recovery searches the owning chat's records using the transcript tail and persists a prompt digest for new runs. Starting a new turn explicitly settles a superseded pause. App-private journal save failures generate a recovery notice. dsh's event format and flush boundary are in `dsh-session/src/types.ts:206–227` and `dsh-session-checkpoint-policy/src/index.ts:64–82`. | `41fd3d48` | `recoveryCanFindTheInterruptedTurnThatOwnsTheTranscriptTail` and existing receipt recovery test. |
| 47 | COPY | Both loops observe paths after successful tool execution and load instructions for the next request. See `dsh-agent-instructions/src/index.ts:330–373`. | `1ed150b6` | `nestedInstructionsAreLoadedAfterTheMutationSucceeds`. |
| 48 | COPY | Depth, directory count and evicted observed paths now produce prompt notices. See `dsh-agent-instructions/src/render.ts:303–313`. | `1ed150b6` | `directoryAndDepthOmissionsReachThePrompt`. |
| 49 | COPY | Project goals are app-owned. Existing files are imported once. File tools can edit the legacy goal file and the existing memory reservation still applies. See `dsh-goal/src/index.ts` and `dsh-tool-goal/src/authority.ts:99–116`. | `db04ecfe` | `projectGoalMigratesOnceAndMemoryStillUsesTheProjectFile`, `legacyGoalFileCanBeEditedAsAnOrdinaryFile`. |
| 50 | DELETE | Bundled scripts now follow ordinary command approval. The first-use matcher, added prompt and standing grant were removed. | `cd501b8e` | `inspectingAnInstalledScriptUsesNormalCommandApproval`. |
| 51 | PROTECTS | Browser auth, SSO, renderer memory and device form safety continue to use the existing policies. | Base `eb6f4f78` | Browser safety sources unchanged. |
| 52 | COPY | A denial applies to the pending call. A repeated request receives its own ordinary policy decision. See `dsh-tools/src/pipeline.ts:431–479`. | `b533c2b2` | `deniedMutationGetsItsOwnDecisionAfterOverflowCompaction`. |
| 53 | COPY | A result over the wire budget keeps UTF-8-safe head and tail with an explicit marker and original success/error status. See `dsh-compaction-tool-result-pruner/src/index.ts:83–121`. | `b533c2b2` | `oversizedToolResultKeepsBothEndsWithoutChangingTheOutcome`. |
| 54 | COPY / DELETE | Background output tracks retained-start and total UTF-8 byte positions. Shell jobs run until settlement, stop, or teardown. Old `ttl_ms` arguments decode without applying a timer. See `dsh-jobs-local/src/ring.ts:37–46,100–111` and `dsh-jobs/src/types.ts:243–247`. | `830e0716` | `reportsTheAbsoluteByteOffsetAfterEviction`, `spawnProcessIsPersistentProcessWithApproval`. |
| 55 | PROTECTS | Project-load access failures still explain the invalid binding. | `1e08b6be`, `c3de3107` | Existing project binding path in `ChatViewModel`. |

## Immediate parents

| Implementation | Parent | Rows |
|---|---|---|
| `b533c2b2` | `eb6f4f78` | 5, 8, 14, 40–41, 52–53 |
| `1ed150b6` | `b533c2b2` | 47–48 |
| `cd501b8e` | `1ed150b6` | 50 |
| `830e0716` | `cd501b8e` | 54 |
| `8634ccfa` | `830e0716` | 10–11, 42–43 |
| `96a74ba8` | `8634ccfa` | 13 |
| `18695d23` | `96a74ba8` | 29, 33 |
| `1bf08c08` | `18695d23` | 35 |
| `db04ecfe` | `1bf08c08` | 49 |
| `73866fe3` | `db04ecfe` | 37 |
| `9ba3f1fb` | `73866fe3` | 9, 38, 45 |
| `7a3d5aca` | `9ba3f1fb` | 23 |
| `41fd3d48` | `7a3d5aca` | 46 |
| `9e9e70d3` | `41fd3d48` | 25, 30 |
| `e71dea82` | `9e9e70d3` | 36 |
| `05e86973` | `e71dea82` | 32 |
| `c2b5a077` | `05e86973` | 23 (compile fix) |
| `61d6167d` | `c2b5a077` | 32 (test import fix) |
| `fc30c329` | `61d6167d` | 29 (restore-notice regression) |

## Test repairs

The inherited test pass was not real: the branch did not compile. Once it compiled,
the focused suite exposed stale and regressed tests. These commits repair the tests
or the one production regression; none changes an inventory verdict.

| Commit | Parent | What it repairs |
|---|---|---|
| `9ceecc5b` | `fc30c329` | `AgentLoopTest`: per-request denial (not the removed latch), the retry policy, and head/tail result truncation. |
| `5ea39829` | `9ceecc5b` | `ContextPreparationTest`: a failed summary surfaces to the caller without rewriting history. |
| `7b2519db` | `5ea39829` | `ChatViewModelTest`: wait for project recovery before sending; use a non-retryable error for the partial-answer retry case. |
| `365b10b5` | `7b2519db` | `CodingSessionsTest`: the recovered projection is trimmed to the active cap and keeps the prior summary and one synthetic tool result. |
| `b75ade70` | `365b10b5` | `WorkspaceMirrorTest`: drive the replacement test through the legacy no-rename receipt path. |

## Verification

Environment: JDK 17 (`/home/hatch/tmp/jdk-17.0.13+11`), Gradle 8.13,
Android SDK 35 (`/home/hatch/android-sdk`), `GRADLE_USER_HOME` a workspace copy
of the prepared dependency cache, `-Djava.net.preferIPv4Stack=true` for the
Gradle/Kotlin daemons, Kotlin compiled in-process, and `LANG=C.UTF-8` for the
test JVMs. The sandbox's default locale is US-ASCII; the mirror test uses a
Unicode path and fails under it. CI is UTF-8, so this is an environment
workaround, not a code change.

Real results from this worktree:

- `:app:compileDebugKotlin` on `05e86973` (the inherited head): **FAILED** —
  `WorkspaceMirror.kt:255` and `:284` declared the same `fingerprint` local.
- `:app:compileDebugKotlin` on `c2b5a077`: **PASSED** (`BUILD SUCCESSFUL in 17m 8s`).
- `:app:compileDebugUnitTestKotlin` on `61d6167d`: **PASSED** (`BUILD SUCCESSFUL in 3m 59s`) after the missing `assertNotNull` import.
- Focused suite on the final tree, 28 classes: **425 tests, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESSFUL in 1m 49s`; final result files in `app/build/test-results/testDebugUnitTest/`).
- `:app:compileDebugKotlin` on the final tree: **PASSED** (`BUILD SUCCESSFUL in 39s`, all tasks up to date).

The first focused run failed 11 of 425 tests. The failures were stale
expectations for mechanisms this sweep removed (denial latch, no-retry policy,
`output_limit` replacement, two-summary cap, exact 512 KiB projection), two
`ChatViewModelTest` races that waited only for `ready` before sending, one
Unicode-path mirror test under the sandbox's US-ASCII locale, and the terminal
restore-notice regression. All are explained; the final run above is after
those repairs.

Parent-failure evidence: `c2b5a077` is proven by the compile failure on its
parent `05e86973`; `fc30c329` is proven by
`restoreNoticeMarksAReplacedSessionAndClearsOnWrite` failing on the pre-fix
tree and passing in the final suite. The other rows name their immediate
parent in the table above and ship the named JiTTest. I did not rebuild every
parent commit: a full Kotlin compile in this worktree takes about 17 minutes,
and there are sixteen parent checkouts. That is the main verification gap.

## Gate fix

CI run `45781513337` on `a8b5d159` ran 1894 tests and failed three. I checked
the parent `eb6f4f78` first, in a detached worktree using the same dependency
cache: all three failing methods passed there (`CoordinatorBudgetTest` 2/2 and
`ConversationTitleLifecycleTest.failedIncompleteOrBlockedToolTurnNeverRequestsTitle`
1/1, `BUILD SUCCESSFUL`). None is PARENT-RED.

| Failure | Verdict | Evidence | Fix commit |
|---|---|---|---|
| `CoordinatorBudgetTest.emptyCloudProjectPinsTheSyntheticBaseline` | SWEEP-CAUSED (test pin) | Branch pin was 7,243; actual request is 7,269. Parent passes at 7,243. The test's dynamic `baseline` checks at lines 56–57 still pass. | `bc14219e` |
| `CoordinatorBudgetTest.emptyCloudProjectPinsTheDeviceBaseline` | SWEEP-CAUSED (test pin) | Branch pin was 7,250; actual request is 7,276. Parent passes at 7,250. Same cause and same +26 delta. | `bc14219e` |
| `ConversationTitleLifecycleTest.failedIncompleteOrBlockedToolTurnNeverRequestsTitle` | SWEEP-CAUSED (test scenario) | Branch times out at the failed-turn wait; parent passes the same test in 18.7 s. The turn still never requests a title; the old empty-response mode now enters the retry path. | `52db883b` |

The coordinator delta is the `run_command` schema added by `05e86973`: cached
output byte paging (row 32) adds the `byte_offset` and `output_stream`
properties. The test sums the serialized tool definitions, and those two
properties add 26 estimated tokens (about 78 bytes at the 3-bytes-per-token
estimate) for both models; the model-to-model difference remains 7 tokens. The
feature needs the properties, so the pinned baselines move by the same
deliberate amount. This is not a bare number bump: the dynamic request size and
the reading still agree, and only the intentional prompt-growth pin changed.

The title failure is the retry policy from `b533c2b2`: `ProviderError.EmptyResponse`
is now retryable, and `AgentLoop.requestWithRetry` makes five retries before it
surfaces `EmptyResponse` (row 40). This test sets `Dispatchers.setMain` to an
`UnconfinedTestDispatcher`; the retry `delay`s run on that virtual scheduler
while the test's `withTimeout` is real-time, so the previous empty-response mode
never advanced. The production retry is intended and is covered by
`PostToolCompletionTest.aBlankBeforeAnyToolAlsoUsesTheRetryPolicy` (six
requests). The title guard test now uses an explicit non-retryable
`ProviderError.IncompleteGeneration("empty")`, which still exercises the
failed/incomplete/blocked turn invariant and the no-title assertion without
depending on the retry scheduler.

Local gate after the fixes: `:app:compileDebugKotlin` passed; the gate classes
ran 14 tests with 0 failures; the 28-class focused suite ran 425 tests with 0
failures, 0 errors, 0 skipped. A combined run of both sets ran 30 classes and
439 tests with 0 failures, 0 errors, 0 skipped.

One additional local flake was observed while rerunning the gate classes:
`ConversationTitleLifecycleTest.cancelledTurnNeverStartsTitleRequestOrRegeneratesLater`
failed once with `expected:<2> but was:<1>` because its wait saw
`acceptedMessageCount == 2` before the second provider call. It passed
unchanged on the next rerun and is not one of the three CI failures; I left it
unchanged.

## Honest gaps

- The inherited branch did not compile, so its earlier report could not have run
  the tests it named. The fixes here restore the compile and the test pass; the
  results above are the first real runs in this worktree.
- Not every parent checkout was rebuilt (see the verification note). The named
  JiTTests and their immediate parents are listed, but only `c2b5a077` and
  `fc30c329` were observed failing on their parents here.
- The local test run needs `LANG=C.UTF-8` and an IPv4 daemon flag in this
  sandbox. CI has a UTF-8 locale and does not need the flag; the code does not
  depend on either.
- SAF providers without rename still use the recoverable create receipt. SAF
  supplies provider-defined rename semantics, and a provider failure or
  process death can leave a temporary sibling visible. Existing legacy
  receipts remain readable.
- Shell writes still reach a private worktree first. Terminal and process
  results expose copy-back failures. A physical Android device is required
  to exercise the JNI process tree, foreground service promotion, and real
  document providers together.
- The local native path retains its capacity preflight. The legacy
  single-value conversation store retains the byte limit it needs for
  migration and recovery.
- Journal records remain atomically updated snapshots backed by durable
  conversation events. Older runs can be recovered for a matching tail.
  There is no UI for switching between arbitrary earlier run snapshots in
  the middle of a newer transcript. Project-copy writes remain best effort
  after the app-private record is saved.
- Command spill files are in Android's app cache and can be reclaimed by the
  platform. Termux operation handles survive subsequent turns in the same
  chat for the lifetime of the view model. Termux owns external execution
  and its reply channel does not survive Rivet process death.

---

# Parallel sessions — Builds 2 and 3

Branch `parallel-builds-23`, based on `batch/surface-fix` at `eb6f4f78`.
Implementation HEAD `45ef8a69`. Nothing was merged, tagged, released, or
version-bumped; no APK was built.

## 1. The brief’s Build 1 premise did not hold in this tree

`parallel-build-1` is not an ancestor of `batch/surface-fix`. Its base is
`0729dabc`; `batch/surface-fix` was 44 commits ahead at `eb6f4f78`, and
`parallel-build-1` was 11 commits ahead of its own base. Build 1 had therefore
not been merged when this branch was made.

I did not merge or rebase. I cherry-picked the Build 1 code and test commits
onto the branch and resolved the overlap with the flaw-family code already in
the batch:

- `ed57f32c` explicit conversation storage target and `SessionRun` extraction
- `1f8a21cc` switching conversations while a turn keeps running
- `91b5f10e` application-scoped runs, approvals, and registry
- `cc8d8a88` immediate stop and cancellable checkpoint cleanup
- Build 1 source-check and stopped-send test commits
- `2171d0ae` adaptation commit: kept the current batch’s live secret redaction,
  run journal/tool receipts, spend guard, content-hash approvals, checkpoint
  error handling, and the merged command/native surface. The Build 1
  `NotificationApprovals` direct-notification path was not restored because the
  flaw-family batch deliberately removed it; the registry updates the
  foreground-service approval state and the notification still opens the app.

This is the main deviation from the brief. Without it Build 2 would have had no
per-session run, storage, or stop foundation to build on.

## 2. Build 2 — two turns in one project

Commit `ac20b46f` (implementation), `45d6025f` (tests).

- `SessionRunRegistry` now keeps a map of active runs instead of a single
  `active` slot. `begin`, `finish`, `isActive`, `hasActiveRuns`, activity rows,
  and the selected/last-run pointer are all per session. Starting B no longer
  replaces or finishes A.
- `ChatViewModel.canStartRun` allows a second cloud turn, caps the project at
  two active turns, and refuses a second local-model turn with a plain
  “Waiting for the local model” notice. The local-model admission remains
  conservative rather than a full queue.
- `liveSession` and `changeSession` resolve the cached `SessionRun` by the
  selected session id, not only `lastRun`. This is what lets a switched-away
  running conversation come back with its stream, transcript, stop control, and
  undo row intact.
- `launchRun` always completes its own registry entry and foreground-service
  reservation in `finally`; it no longer cleans up only when it is the one
  `active` run.
- `RunCheckpointGate` accepts a shared mutation lease. The view model passes one
  lease to every run in the project, so two same-project mutating batches
  serialize instead of each gate carrying its own mutex.
- `PersistentProcessService` reports “N turns running” and offers “Stop all”
  when more than one turn is active, while a single turn keeps the existing
  “Stop” action. In-app `stop()` still stops only the selected run, and
  `stopForApproval` finds the run by the approval’s session id.
- `openProject` and `changeSession` create a fresh `SessionRun` for the new
  conversation instead of mutating the currently attached run, so opening B
  cannot overwrite A’s in-memory state.

## 3. Build 3 — parallel sessions across projects

Commit `ac20b46f` (implementation), `45d6025f`/`45ef8a69` (tests).

- `WorkspaceSelection.select` no longer releases the previous project’s
  persisted URI grant. Grants are per tree and must outlive the view change;
  the old release was the direct SAF failure for a background project.
- `WorkspaceSelection.view(uri)` was added for showing an already-granted
  session project without taking a new grant or releasing another one.
  `changeSession` uses it, and now refreshes goal/memory from the selected
  session’s project rather than the global pointer. The project name and
  identity follow the selected session.
- `ChatViewModel.startTurn` captures the workspace from
  `currentSessionWorkspaceId`, not from `workspaceSelection.restore()` at
  coroutine start. A’s turn can no longer pick up B because B was opened while
  A was waiting to start.
- `TurnRunContext` carries the turn’s workspace id. `RuntimeController` keeps a
  mirror per workspace id and `activeMirror()` selects the turn’s mirror;
  checkpoint begin/finish/post/manifest, run checkpoints, pending-change
  retry/discard, and command execution use the requested workspace instead of
  the currently viewed one. `WorkspaceMirror` instances allow their own
  project’s operations; viewing another project is no longer treated as an
  access loss.
- `openProject` is allowed while another project’s turn is running. It does not
  stop the previous project’s processes when that project still has an active
  run, and it only rebinds the browser when no run is active.
- `workspaceIsCurrent` is no longer a global-selection equality check in the
  coordinator or supervisor. The captured SAF handle is the authority; a
  project that loses its grant still fails naturally at the workspace call.
- The turn-level `awaitIdentityChange` cancellation race was removed. Looking
  at another project no longer cancels the turn.

## 4. Tests

### Ran

- `:app:compileDebugKotlin` — **BUILD SUCCESSFUL**.
- `RunCheckpointGateTest` — `OK (5 tests)`.
- `ChatViewModelTest` — 71 run, **15 failures**; all failures are in the
  existing 5-second-timeout group, not assertion failures:
  `streamingPreviewIsTransient…`, `sessionLimitKeepsLastGoodState…`,
  `aRejectedEffortOffers…`, `unexpectedPersistenceFailure…`,
  `mutationAtSessionLimit…`, `stopWhilePreparing…`,
  `unavailableCommandReturns…`, `retryAfterAPartialAnswer…`,
  `acceptanceHappensBeforeAProviderLoad…`, `oversizedPromptLimit…`,
  `laterCheckpointPostFailure…`, `turnRunsUnderForegroundService…`,
  `anEffortRefusedInsideTheStream…`, `nestedInstructions…`, and
  `streamingReasoningAccumulates…`.
- Individually re-run and **passing** after the final implementation compile:
  `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable`,
  `conversationSwitchKeepsTheOriginalTurnLiveAndDurable`,
  `theUndoBarBelongsToTheSessionThatMadeTheChange`,
  `backgroundApprovalIdentifiesItsConversationAndStopsOnlyItsRun`,
  `dismissingTheUndoBarHidesItAcrossSwitchAndRestartWithoutUndoing`, and
  `cancellingSummaryPreservesPriorActiveContextAndCanonicalHistory`.
- `projectSelectionStartsBoundConversationAndHistoryKeepsItsProject` passes
  after adjusting its old expectation that resuming a session kept the other
  project’s name; the row now reports the session’s own project.

### JiTTests

- `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable` starts A,
  opens B, starts B, returns to A, finishes A, then finishes B. On the
  pre-Build-3 parent, opening B is blocked by `openProject` while a run is
  active and the turn is bound to the global project; the test cannot reach the
  two-live-turn state.
- `conversationSwitchKeepsTheOriginalTurnLiveAndDurable` now sends the second
  turn after switching. On the pre-Build-2 parent that send is refused by
  `canStartRun`’s one-turn-at-a-time guard.

I ran both tests on a detached worktree at `2171d0ae` (the branch tip before
the Build 2/3 implementation, i.e. the Build 1-adapted parent). Both failed
with the expected five-second await timeouts. On this branch both pass.
The worktree was removed afterwards; no base ref was changed.

## 5. Honest gaps

- Build 2 is not a complete two-turn product. Approvals are queued in one
  broker but the in-app dialog shows one selected approval; the other is
  represented as a background approval and is not presented side by side.
  (The queue itself was rechecked and is not dropped; see §7.)
- Browser state was app-global before the review fix; §7 now gives each
  project its own `BrowserSession` and page state. Phone capture, the
  interactive terminal, and the toolchain remain app-global.
- `WorkspaceSelection` remains the single “viewed project” preference. The
  branch separates grant lifetime and runtime mirrors, but does not introduce
  the `ProjectCatalog`/`CurrentProjectView`/`ProjectRuntime` model from
  `parallel-sessions-xproject.md`.
- Previews and background processes are not restarted or migrated on a project
  view change; only the destructive stop for a project with no active run was
  removed.
- The Build 1 source-check tests were cherry-picked, but the full merged
  title/ChatVM suite was not rerun after the final Build 2/3 commit. The 15
  timeout failures above were the real result of the focused ChatViewModel
  class before the gap fixes; CI remains the final gate.
- `AgentLoopTest` could not be compiled by the manual harness because that
  source file depends on `AgentToolExecutorTest` helpers outside the harness’s
  file list; it was not run here.

## 6. Operational notes

- Base was not rebased or chased after branch creation.
- No merge, PR, tag, release, APK, versionName, versionCode, or self-updater
  change was made.
- Files were added by name. Untracked scratch harness files were left alone.

## 7. Gap fixes after Kaiser’s review

Reviewed parent: `2ad56c1b` (the previous branch tip). Gap-fix commits:
`eeabde8a` (implementation), `52bc21f5` (tests), and `de3e031a` (stopping a
turn during the local-admission preflight also cancels that admission), with
this report commit after them.

### Fix 1 — browser state is per project

`BrowserRuntime.forProject(app, models, identity)` now caches one
`BrowserSession` per project identity. Each session keeps its own URL, tabs,
reader state, console, and project snapshot store; `bindProject` already
persisted and restored the per-project tab state. The view model’s `browser`
getter now returns the viewed project’s session, and `showBrowser(identity)`
binds the viewed session without touching another project’s session.

A turn no longer uses the view model’s global browser object. At turn start it
resolves `runBrowser = browserFor(workspaceId)`, binds that project, and builds
`BrowserTools(runBrowser)` for the whole turn. `beginAgentRun`, preview starter,
custom-tab handoff, `endAgentRun`, and chat-preview dismissal all use that
run browser. Selecting project B changes only the viewed session; A’s
captured `runBrowser` and its page stay intact. Switching back restores A’s
session, and its persisted snapshot is where it left off.

Test: `eachProjectKeepsItsOwnBrowserSession`. It asserts distinct session
objects for two projects, that inserting B leaves A’s `projectKey` untouched,
and that returning to A returns the same session. On `2ad56c1b` it fails at
“each project needs its own browser session”; on this branch it passes.

Remaining browser limit (honest): a background project has no attached
WebView renderer, so its text/read/find/open-text actions work on its own
state, while renderer-dependent visual actions may report
`browser_renderer_unavailable` until that project is viewed and gets the
renderer. That is safer than hijacking the viewed page, but it is not full
visual browsing in the background.

### Fix 2 — second local turn queues

`SessionRun` now records whether its provider has been resolved
(`providerKnown`). When a local turn is active, starting another turn first
resolves that turn’s provider. A local turn is put in `queuedLocalTurns` and
its session is marked queued in `SessionRunRegistry`; a cloud turn continues to
start immediately (subject to the existing two-cloud-turn cap).

A queued turn has `streaming = true`, activity “Waiting for the local model…”,
is visible as a running conversation row, accepts its user message durably, and
keeps the same `SessionRun` when the user switches away and back. `stop()` on a
queued turn removes it from the queue and marks it stopped; it never starts.
`launchRun` drains the queue when a local turn finishes or stops, starting the
next local turn automatically.

Tests:
- `secondLocalTurnQueuesAndCanBeStoppedBeforeItStarts` — queues B, verifies
  “Waiting for the local model…”, stops it, releases A, and verifies B never
  reaches the provider while its message is preserved.
- `queuedLocalTurnStartsWhenTheRunningOneFinishes` — queues B, finishes A,
  verifies B starts once and returns “second done”.

Both fail on `2ad56c1b` with timeouts at the pre-fix rejection path and pass on
this branch. The queue is in-memory only; a process death loses a queued turn,
which is not claimed as durable.

### Check only — approvals under parallel runs

No approval change was needed. The broker is a FIFO queue:
`AgentApprovalGate.await` adds a `Pending` and publishes the head;
its `finally` removes only that waiter and promotes the next; `resolve` only
accepts the current head and returns false for an old token. Thus a second
run’s approval waits, remains in `mutablePending`, and is promoted after the
first resolves. `SessionRunRegistry` observes `approvals.pending` and updates
the owning session; `project()` exposes the selected one as `pendingApproval`
and another as `backgroundApproval`.

Evidence run: `AgentApprovalGateTest` — `OK (8 tests)`, including
`concurrentApprovalsResolveInFifoOrder` and
`cancelOwnerDropsOnlyThatOwnersPendingApproval`; and
`backgroundApprovalIdentifiesItsConversationAndStopsOnlyItsRun` on this branch.
Verdict: approvals queue correctly; never dropped or stranded by the first
resolution. No new approval, cap, or turn-block was added.

### Verification after the gap fixes

- `:app:compileDebugKotlin` — **BUILD SUCCESSFUL**.
- `eachProjectKeepsItsOwnBrowserSession` — pass.
- `secondLocalTurnQueuesAndCanBeStoppedBeforeItStarts` — pass.
- `queuedLocalTurnStartsWhenTheRunningOneFinishes` — pass.
- `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable` — pass.
- `conversationSwitchKeepsTheOriginalTurnLiveAndDurable` — pass.
- `backgroundApprovalIdentifiesItsConversationAndStopsOnlyItsRun` — pass.
- `AgentApprovalGateTest` — 8/8 pass.
- `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable`,
  `conversationSwitchKeepsTheOriginalTurnLiveAndDurable`, and
  `eachProjectKeepsItsOwnBrowserSession` re-run after the final compile — pass.
- Parent-red: all three new tests were also run on a detached `2ad56c1b`
  worktree. `eachProject…` failed the session-identity assertion; both local
  queue tests timed out at the old rejection. The worktree was removed after.

## 8. Gate fix — Python source checks on `4f54befd`

CI run `45788418151` failed 2 of 100 Python checks. Both were **STALE**, not
production regressions. Fix commit: `faa336ce` (`scripts/test_fix_round.py`,
`scripts/test_improvements.py`). Full Python suite after the fix: **Ran 100
tests, OK**. `:app:compileDebugKotlin` also succeeds.

### 8.1 `test_compaction_publishes_start_and_scrolls_to_the_row` — STALE

Failed on:

`finally {\n                        if (activeRun === owner) owner.update { it.copy(compacting = false) }`

The compaction behaviour is intact, but the owner check moved from the single
`activeRun` property to the registry when two turns became possible. It now
clears the flag exactly as before, for the run that owns the gap, in
`ChatViewModel.compactHistory`:

`finally { if (runRegistry.isActive(owner)) owner.update { state -> if (state.compacting) state.copy(compacting = false) else state } }`

`onCompactionStarted = { if (runRegistry.isActive(owner)) owner.update { it.copy(compacting = true) } }`
is still present. The UI keys and scroll guard asserted by the same test are
unchanged and still pass. The test now pins the registry-owned finally and the
flag clear, and fails if either disappears.

### 8.2 `test_empty_draft_is_reusable_and_absent_from_sidebar_recents` — STALE

Failed on:

`reuseEmpty = activeRun == null && selectedState.value.goal == null`

The guard is intact but now asks the registry whether **any** run is active,
which is the correct parallel-safe form:

`reuseEmpty = !runRegistry.hasActiveRuns() && selectedState.value.goal == null`

Other assertions in the test (`reuseEmpty: Boolean = false`, the
`NOT EXISTS(... events ...)` query, `hasMessages`, and the sidebar filter) are
unchanged. The updated assertion is at least as strict: an empty draft is still
reused only when no turn is active and no goal is set.

### 8.3 Verification

- Full Python suite: `Ran 100 tests ... OK`.
- `:app:compileDebugKotlin`: **BUILD SUCCESSFUL**.
- Focused parallel/gap tests: `eachProjectKeepsItsOwnBrowserSession`,
  `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable`,
  `conversationSwitchKeepsTheOriginalTurnLiveAndDurable`,
  `secondLocalTurnQueuesAndCanBeStoppedBeforeItStarts`,
  `queuedLocalTurnStartsWhenTheRunningOneFinishes`, and
  `backgroundApprovalIdentifiesItsConversationAndStopsOnlyItsRun` — all pass.
- `AgentApprovalGateTest` — 8/8 pass.
- Test-only stability commit `aba7cbda` gives the project-browser tests a
  15-second project-open window instead of the shared 5-second helper; no
  production code changed for it.

## Gate diagnosis (Sol)

[CI run 45803262155](https://github.com/Kaiser0733/rivet/actions/runs/45803262155)
on `a3cb363e` recorded 18 failures in 1,928 Kotlin tests. Its JUnit XML
recorded 14 deadline expirations and four assertion failures. All 18 were
production regressions. The 5-second deadlines exposed missing state changes.
The existing wait budgets and assertions were retained.

The three unmodified classes reproduced the same 18 failures locally out of
126 tests. This used JDK 17, `LANG=C.UTF-8`, the warm Gradle classpath and the
existing Robolectric SDKs. The local assertion output matched the CI values,
including the title test's two calls and discard's `Expected mismatch`.

`SessionRunRegistry.begin` started requiring a stored conversation ID in
`ac20b46f`. The single-transcript `AgentSessionPersistence` path still
allows an absent ID. Those turns ran provider code, but owner checks
skipped previews, transcript writes, completion, and cancellation. The
registry now tracks these turns. A follow-up sent while its previous turn is
finishing waits for that owner's job before admission.

| Test | Original CI failure | Bucket | Root cause | Fix |
| --- | --- | --- | --- | --- |
| `ChatViewModelTest.streamingPreviewIsTransientAndCompletedMessageReplacesIt` | :532, expected `# Finished`, got empty preview | REAL | The unregistered run could receive deltas but could not publish the transient preview. | `a743f632` |
| `ChatViewModelTest.sessionLimitKeepsLastGoodStateWithoutRetryAndNextTurnCanRun` | :657, 5-second deadline | REAL | The run skipped the assistant save that would surface the limit and skipped its terminal state. | `a743f632` |
| `ChatViewModelTest.aRejectedEffortOffersTheNextStepDownAndResendsTheSameMessage` | :1717, 5-second deadline | REAL | The lower-effort replay lacked an owner to commit and publish its successful reply. Recovery actions now also wait out an earlier owner's cleanup. | `a743f632` |
| `ChatViewModelTest.unexpectedPersistenceFailureDoesNotRetrySameTranscript` | :684, 5-second deadline | REAL | The ID-less owner check skipped the failing assistant save and never published the storage error. | `a743f632` |
| `ChatViewModelTest.mutationAtSessionLimitNeverRequestsApprovalAndClearAllowsNextTurn` | :832, 5-second deadline | REAL | The ID-less turn skipped durable tool events and could not publish the session-limit result. | `a743f632` |
| `ChatViewModelTest.stopWhilePreparingKeepsTheAcceptedMessageAndStartsNoSecondTurn` | :595, 5-second deadline | REAL | The preparing turn was absent from the registry, and a second send could accept another bubble before admission. Stop now cancels the one registered job and preserves its prompt. | `a743f632` |
| `ChatViewModelTest.unavailableCommandReturnsToolResultAndModelContinues` | :494, 5-second deadline | REAL | The unregistered turn skipped the tool failure and follow-up assistant events in the durable and visible transcript. | `a743f632` |
| `ChatViewModelTest.retryAfterAPartialAnswerDoesNotSendThePromptTwice` | :1759, 5-second deadline | REAL | The owner check dropped the incomplete assistant event and the replay's completion, breaking transcript reuse. | `a743f632` |
| `ChatViewModelTest.acceptanceHappensBeforeAProviderLoadThatNeverReturns` | :613, 5-second deadline | REAL | The prompt appeared, but Stop treated its unregistered job as unstarted and left the blocked provider load running. | `a743f632` |
| `ChatViewModelTest.oversizedPromptLimitRollsBackAcceptedBubbleAndSkipsFinallySave` | :2599, 5-second deadline | REAL | The oversized-prompt catch rolled back the bubble, then skipped the error and idle state because the turn had no registry entry. | `a743f632` |
| `ChatViewModelTest.projectSelectionStartsBoundConversationAndHistoryKeepsItsProject` | :164, expected `project`, got `Another project` | REAL | History published the new session ID with the old viewed project. Cached runs could skip restoring the bound project entirely. The selected state now publishes after resolving the project and browser. | `cef339c9` |
| `ChatViewModelTest.laterCheckpointPostFailureDoesNotHideSavedMutation` | :468, 5-second deadline | REAL | The ID-less turn could perform mutations but skipped transcript updates and completion publication. | `a743f632` |
| `ChatViewModelTest.turnRunsUnderForegroundServiceWithOngoingNotificationAndStopsOnEnd` | :1562, 5-second deadline | REAL | The service started and the provider answered. The missing owner suppressed the final answer and idle state the test awaited. | `a743f632` |
| `ChatViewModelTest.anEffortRefusedInsideTheStreamStillOffersTheStepDown` | :1796, 5-second deadline | REAL | The streamed refusal offered a step-down, but the unregistered replay could not publish its completion. | `a743f632` |
| `ChatViewModelTest.nestedInstructionsAreLoadedBeforeFirstMutationApproval` | :919, 5-second deadline | REAL | The unregistered owner skipped durable tool events and the final reply after the nested instructions were loaded. | `a743f632` |
| `ChatViewModelTest.streamingReasoningAccumulatesSeparatelyAndSurvivesTurnCompletion` | :1671, 5-second deadline | REAL | The owner check suppressed both reasoning and answer previews for the ID-less session. | `a743f632` |
| `ConversationTitleLifecycleTest.firstSuccessfulTurnTitlesNewConversationWithoutChangingEvents` | :100, expected 3 provider calls, got 2 | REAL | The title could appear during first-turn cleanup. Send accepted the follow-up, admission dropped it while the old owner held the slot, and the old cleanup cleared its streaming state. | `a743f632` |
| `WorkspaceMirrorTest.runtimeDiscardChecksExactSelectionAndUnblocksCommandsAndSafTools` | :449, `Expected mismatch` | REAL | Explicit discard used the background mirror lookup, which ignores viewed selection. The action now uses the viewed mirror and its selection check during staging. | `8c4740f6` |

The regression tests also ran against the original production classes.

- `legacyStoreWithoutSessionIdPublishesAndPersistsTheCompletedReply` timed out
  waiting for the reply. The strengthened Stop test found no registered owner
  after the provider load had started.
- `aFollowUpDuringFirstTurnCleanupRunsOnceAndKeepsTheGeneratedTitle` sent the
  follow-up while the previous owner still held the slot. The follow-up reply
  never arrived.
- The strengthened `openingAnotherProjectLeavesTheRunningProjectLiveAndWritable`
  observed B's project name when reattaching running A.
- The strengthened discard test failed at its pre-existing mismatch assertion.
  It also checks the viewed selection and SAF bytes after rejecting a switch
  during the refresh.

### Local verification

- `:app:compileDebugKotlin`, `:app:compileDebugUnitTestKotlin`, and the
  filtered `:app:testDebugUnitTest` passed on the fixed source with
  `LANG=C.UTF-8`. The same 136 tests passed in a direct JUnit/Robolectric run
  of the Gradle-built classes.
- `ChatViewModelTest` 75/75, `ConversationTitleLifecycleTest` 12/12,
  `WorkspaceMirrorTest` 41/41, and `AgentApprovalGateTest` 8/8 passed.
- The run covered cross-project continuation and reattachment, the per-project
  browser, queued local-turn admission and Stop, conversation switching,
  background approval ownership, and FIFO approval resolution.
- All 100 Python source checks passed.

---

# Rivet N1–N7 device-report fixes

Branch `fix-n1n7` starts at `6f9f78adaf462b8daef3e539c7375084f36bd134` on `batch/surface-fix`. The parent column gives the immediate parent of each implementation commit. The regression run uses the original branch point's production code with the new tests copied in.

| Item | Implementation | Parent |
| --- | --- | --- |
| N1 | `0d78aa73`, `88a03972` | `6f9f78ad`, `a18a8882` |
| N2 | `12429cfa` | `0d78aa73` |
| N3 | `a18a8882`, `9ba48327`, `d095dc34` | `3908446b`, `88a03972`, `565143ed` |
| N4 | `135b8513` | `12429cfa` |
| N5 | `889972d5` | `135b8513` |
| N6 | `ac8b7e8b` | `889972d5` |
| N7 | `3908446b`, `565143ed` | `ac8b7e8b`, `9ba48327` |

## N1 · Termux replies

The branch point already has the explicit private receiver and decodes Termux's `result` bundle. For runs with a project output directory, `TermuxFileWait.kt` discarded the decoded callback when the files were missing or unreadable. It also waited past a published exit status when both streams were empty. The wrapper redirected both streams, so a valid callback could arrive without any output to recover.

`TermuxCommand.kt` and `TermuxBridge.kt` return a bounded preview of each stream alongside the saved files and keep the command's exit status. `TermuxFileWait.kt` prefers a completed file result, accepts useful callback output when the files are unavailable, and preserves a Termux error if neither path supplies output. The file marker can complete a silent command. The callback transport uses the [Termux RUN_COMMAND result contract](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).

JiTTests exercise the saved-output shell wrapper with real stdout, stderr and exit status, the file-wait path with an unreadable project and a usable callback, and a successful command with empty streams.

## N2 · Starter openings

`DsmlToolCalls.kt` already intercepts streamed DSML and dispatches complete calls through the normal agent loop. The tester's envelope has a closed `run_command` invocation followed by an empty `git_status` invocation with no closing tag. The parser lost that second call and could also absorb a following invocation into an earlier unclosed one. It now splits on invocation starts and accepts an omitted closing tag for a blank argument body. Native tool calls retain precedence.

The JiTTest streams the tester's shape one character at a time. It checks that the opening sentence is the only visible text and that both tool names and argument objects reach the agent's tool-call response.

## N3 · Compaction, worker output, and recall

- `CodingSessions.kt` commits the visible compaction notice with the durable checkpoint, including the storage-pressure path. Previously manual and automatic compaction relied on a later save through `ChatViewModel.kt`, and storage-pressure compaction skipped that save. New markers live in the display history. The projection validator still accepts earlier saved markers.
- `ContextPreparation.kt` pins the session's explicit goal when summarizing. `TaskCheckpoint.kt` prioritizes short user quotes that explicitly pin a fact. `ArchiveRecall.kt` recognizes the pinned-number question and the existing archive answer path includes the saved goal for a combined question.
- `ResultEnvelope.kt` and `SubagentContext.kt` bound the coordinator's awaited payload to 6 KiB and each pushed payload to 3 KiB. Previously the limits were 24 KiB for an await and up to 32 KiB for a pushed result. `AgentContext.kt` can compact oversized legacy await results into a structured 3 KiB result while keeping the call/result pair and the original event history.
- `ChatScreen.kt` takes a reader to a newly submitted command reply even when they were scrolled back. `ChatViewModel.kt` remaps transcript metadata when inserting a command notice drops an old visible row.

JiTTests reopen a newly committed checkpoint before any further save, compact a 33-turn history with an oversized worker result in the newest group, check truncation at both worker delivery points, and exercise a 33-turn saved-goal and pinned-5000 round trip. The transcript test scrolls away from a compaction marker, inserts a `/goal` reply, and verifies that the reply comes into view.

## N4 · Phone captures in the project

A bound project already had a SAF write path in `ChatViewModel.kt`. `PhoneCaptureTool.kt` treated the writer as optional and reported the private cache file as a successful deliverable when there was no destination. Successful results now require a capture saved through the conversation's project grant. The model's vision attachment can still use the local capture while the chat image and file tools use the project-relative path.

The JiTTest submits a capture without a workspace writer and checks that it returns a tool error before invoking capture. The bound-path test verifies that the reported project path and the vision image are both available to their consumers.

## N5 · Worker selection

`ChatViewModel.kt` let an earlier transcript read publish after another selection or after close. One selected worker ID now owns the sheet, older reads are cancelled, and `RivetApp.kt` and `WorkerSheet.kt` use the same loaded record for the title and selected chip. The chip uses Compose's selected state for its appearance and accessibility.

The JiTTest closes the sheet with a read pending and checks that the old transcript cannot reopen it.

## N6 · Goal notice

`GoalMemory.kt` put an excerpt of automatically recorded assistant progress inside the `/goal` status. The excerpt was clipped at 160 characters and looked attached to the assistant's reply. Status now shows the goal, state and set date. `SlashCommands.kt` also normalizes invisible formatting within a repeated slash prefix, which could previously send a visually correct command to the unknown-command path.

JiTTests verify status with a long prior assistant answer and dispatch of a slash prefix containing a zero-width character. An intermittent failure from byte-identical plain `/goal` input did not reproduce in code. Its device input bytes were unavailable.

## N7 · Jump to latest

The chip exists at the branch point in `ChatScreen.kt`. Its visibility depended on follow mode and a 72 dp near-bottom threshold as well as the list's scroll state. The chip now appears whenever the conversation can scroll forward, has an accessibility button role, and reattaches follow when pressed.

The JiTTest moves the real Compose transcript a small distance from the bottom, presses the chip and checks that it disappears at the end. The existing longer gesture test covers following a growing reply after the jump.

## Verification

### Gate re-run 45744527879

CI failed two browser tests that this branch does not modify:
`BrowserEvalSessionTest.evalReturnsBoundedSuccessAndOrigin` and
`BrowserKeyModalTest.browserKeyStillSucceedsWithoutAModal`.

Both files, and the browser production code they exercise, are byte-identical
at the branch point `6f9f78ad` and at `dd0cf165`:

    git diff 6f9f78ad..dd0cf165 -- app/src/main/java/com/kaiser/rivet/browser \
                                     app/src/test/java/com/kaiser/rivet/browser

is empty. The six tests in the two classes pass on the parent checkout and on
the branch. The CI failure is therefore parent-red, not branch-broke.

### Browser teardown race

The failure is in `@After`, not in either test body: kotlinx-coroutines-test
reports that `Dispatchers.Main` is used concurrently with `resetMain()`.
`BrowserSession.onPageFinished` starts the post-load budget job, which jumps
to `Dispatchers.Default` and then hands back to `Dispatchers.Main`. When the
test ends before that handoff, the handoff can read Main while the next
`resetMain()`/`setMain()` writes it.

`BrowserSession.awaitPendingWorkForTest()` now cancels and joins the session's
transient renderer jobs. Both test classes wait for it before resetting the
test dispatcher. This is a test-support seam; no production behaviour changes.

### Local results

- `BrowserEvalSessionTest` and `BrowserKeyModalTest`: 6 tests green on
  `6f9f78ad` and on `dd0cf165` with the fix.
- Full `:app:testDebugUnitTest`: 1904 tests, 1903 pass. The only failure is
  `WorkspaceMirrorTest.materializesTextBinaryNestedUnicodeAndEmptyFiles`,
  which also fails on `6f9f78ad` in this container; the CI gate did not
  report it.
- `python3 -m unittest discover -s scripts -p 'test_*.py'`: 100 tests OK.

## Honest gaps

- No handset was attached. The Samsung callback from another Android package, live starter-provider output, Android capture consent and notification, SAF behavior on that device, and visual rendering on its screen still need a device pass.
- The Termux report's package-targeted callback predates the explicit private receiver at the branch point. The reproduced drop on this branch was in the file-result path. The reported Termux storage appops were outside this change.
- The recall fixtures verify Rivet's saved state, provider request preparation, and archive reply. They do not measure factual recall across live providers or reconstruct device prompts beyond the captured evidence.

---

# Final check — fully merged batch @5cec741a

Reviewed the merged range `eb6f4f7..5cec741a` at the seam files:
`ChatViewModel.kt`, `RuntimeController.kt`, `CodingSessions.kt`,
`TaskCheckpoint.kt`, `SessionRun.kt`, `SessionRunRegistry.kt` and
`report.md`. The merged-batch CI gate is green on run `45859986798`; no CI
run or APK build was dispatched from this check.

## Found and fixed

Fix commit: `5b972ec4`.

### 1. Foreground command sync followed the viewed project

`RuntimeController.releaseCommandWorktree` retained a sweep-side
`selection.currentIdentity() != plan.identity` guard after the parallel
merge. A command started by a run in project A, while the user then viewed
project B, finished with `sync = "pending"` and never wrote its worktree
changes back to A's SAF tree. The captured `plan.mirror` is the correct
authority for a per-project command; viewing another project is not a
workspace change for that run. The guard was removed.

JiTTest: `WorkspaceMirrorTest.foregroundCommandSyncsItsOwnProjectAfterViewingAnother`.
The test starts a command under `TurnRunContext("session-a", tree)`, switches
the viewed project before the process returns, and requires the captured
project's file to be synced. It failed on the pre-fix tree with
`sync = "pending"` and passes after the fix.

### 2. Dead recovery path left by the sweep-wins resolution

`InterruptedTurnRecovery.RecoveryPlan` and `plan(...)` were unreachable:
`recoverInterrupted` uses the sweep append path by design, and the parallel
`summaryBytes` parameter was no longer read. Removed the dead data class,
function, and parameter. This changes no recovery behavior; the existing
`CodingSessionsTest` recovery-at-cap coverage remains green.

## Checked and left alone

- ChatViewModel manual and automatic compaction use the N1–N7 atomic notice
  path; the task-checkpoint pinned-quote priority and sweep omission flag
  coexist.
- `SessionRun` per-run state and `SessionRunRegistry` rendering were checked
  for selected-run leakage. The only cross-project sync defect found is
  fix 1.
- `ChatViewModel` approval identity and queued-local paths were inspected;
  no merge-conflict regression was found beyond the per-project command sync
  above.
- No conflict markers remain.

## Verification

- `:app:compileDebugKotlin`: BUILD SUCCESSFUL.
- Broad local JUnit set: **377 tests, 0 failures**, covering
  `ChatViewModelTest`, `ConversationTitleLifecycleTest`,
  `CodingSessionsTest`, `WorkspaceMirrorTest`, `AgentToolExecutorTest`,
  `AgentLoopTest`, `RunCheckpointGateTest`, `BrowserProjectScopeTest`,
  `CommandToolTest`, `ProjectBindingTest`, and the N1–N7 feature classes
  (`BuiltInSlashTest`, `DsmlToolCallsTest`, `BrowserEvalSessionTest`,
  `BrowserKeyModalTest`, `ContextPreparationTest`, `WorkerPromotionTest`,
  `PhoneCaptureToolTest`, `TermuxBridgeTest`, `TermuxFileWaitTest`,
  `ResultEnvelopeTest`, `SubagentContextTest`, `TaskCheckpointTest`).
- `WorkspaceMirrorTest` re-run after the final test cleanup: **43 tests OK**.
- Python suite: **100 tests OK**.
- `TranscriptScrollTest`: compiles, but the offline manual harness cannot
  launch Compose's `ComponentActivity` (missing test manifest support and
  hamcrest on the manual classpath); the Gradle unit-test configuration
  cannot resolve its offline test dependencies in this container. The
  failures are harness setup, not assertions. It was not rerun through CI.

## Model/tooling note

No model-side rate-limit or stream-stall errors surfaced during this check.
Time was dominated by the offline Gradle compile (about four minutes per
run) and the manual JUnit harness; there were no unexplained stalls.

</details>

</details>

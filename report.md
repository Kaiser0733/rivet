# Rivet 2.2.0 environment pack

Branch: `fix/env-bridge-browser`; parent: `0bc4de7bf04f4b55f842c062e36febfacdaaba0a` (Rivet 2.1.3 / 42). This branch does not change the app version. All Rivet implementation and test code was written by GPT-6.2 Astra subagents at max reasoning after the cloud computer was attached. Maki reviewed and integrated their changes, ran the combined checks, wrote this report and published through the GitHub connector as Kaiser0733.

## A. Termux exit status

`TermuxResult.kt`, `TermuxBridge.kt`, `TermuxFileWait.kt`, and `AgentLoop.kt` distinguish bridge status from shell exit. [Termux's contract](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent#run_command-intent-result-extras) uses `Activity.RESULT_OK` (−1), not 0, to report transport success. Exit 0 stays successful with stderr present. The result includes both streams. Three nonzero/transport failures lock the tool; malformed arguments do not count toward the lock.

**Parent:** `TermuxAgentResultTest` stopped after three warning-producing successes; nonzero output returned the wrong failure code. Its no-broadcast control already passed. An independent 28-test Kotlin/JUnit/Robolectric run using the real loop, result receiver and Bash had nine failures on the parent and 28 passes with A.

## B. Shared Termux and sandbox workspace

`TermuxWorkspace.kt`, `TermuxBridge.kt`, `TermuxCommand.kt`, `RuntimeController.kt`, `WorkspaceMirror.kt`, and `ChatViewModel.kt` route commands to an explicitly granted, supported local project. A per-call write/read check proves the same folder is visible to both sides before the script runs. The tool result names `workspace_path` and `file_tool_root`; the command environment exposes `RIVET_WORKSPACE`. Private absolute commands are explicitly not shared. The initial refresh covered its selected local path, not a separately granted nested or opaque alias. A dirty private mirror is not overwritten; see the fix round below. Losing the project grant fails instead of silently running in HOME.

**Parent:** `TermuxSharedOutputTest` observed the user command execute in HOME after shared setup failed. All four original `TermuxSharedProjectTest` cases hit behavior failures: missing output, read-only dispatch, dirty-mirror handling or wrong project scope. Six focused JVM/Bash checks passed with B. Real Android UIDs, OEM storage policies and removable storage still need a phone. At the initial audit pin, opaque/cloud providers and inaccessible folders failed without an automatic fallback. The fix round below adds private bounded sync for supported opaque providers; it never uses a public `Download` detour.

## C. Browser load, waits, renderer and raw text

`BrowserSession.kt`, `BrowserTools.kt`, `ReaderService.kt`, `BrowserActionLock.kt`, `ProjectToolDeadline.kt`, `BrowserHost.kt`, `LiveBrowserCard.kt` and the browser bitmap/cache helpers cover these paths:

- **C1:** One chosen reader or rendered route per open; reader text is returned in that call. The original public auto-open did two loads instead of one. The rendered preview made a surplus request before navigating.
- **C2:** Bounds cover the queue, reader request and body, WebView startup, page callbacks and DOM probes. A timed-out navigation is stopped. Outer cancellation is not mislabeled as a page timeout. On the parent, a queued call still ran after its bound and a late reader stream escaped the whole-call timer.
- **C3:** Startup or renderer death ends the pending call with the actual cause and puts a stopped state on the card. The next visual call can start a fresh renderer. The parent death path returned `browser_timeout`, not `browser_renderer_died`.
- **C4:** Paint probes and stored thumbnails are downsampled before allocation; explicit screenshots keep their size. The test fixture went from an 800×1,200 probe to 320×480. That is bitmap geometry, not a measured PSS reduction. Existing 250 MB / 2 GB choices, default 2 GB, loopback exemption and renderer termination order stay intact.
- **C5:** Known raw/text routes bypass the renderer. Raw source keeps indentation and final newline, and source that looks like HTML is not handed to the readability heuristic. The parent returned empty text on one already-attached path and stripped formatting on another.

**Parent:** the final 13 engine/reader JiTs failed against the real parent classes and passed against the engine plus its tool wiring. Gradle independently reproduced the extra load, wrong result codes, hung callback, full-size paint frame and raw-text loss. Physical Chromium startup/death at the target RAM level, PSS, PixelCopy support and OEM/WebView differences are unverified.

## D. Sandbox Python TLS

`Toolchain.kt`, `toolchain/src/main/assets/python-network/*.py`, and `toolchain/python-recipe.md` load the required native modules from the installed directory instead of relying on their farm links. Setup refuses to publish a broken Python entry point. The initial native import failure named the module and recorded failure for later children when the status record was writable. That disk-only latch had an unwritable-directory gap; see the fix round. Neither change weakens certificate verification.

**Parent:** same five tests with real host CPython 3.12 shared extensions and the shipped stdlib had four failures, reproducing both field messages; 5/5 passed with the fix. The independent Toolchain JVM run went from 9/11 to 11/11. Real constrained Linux `dlopen` failures were reported; the original phone's memory cause, Android loader and live HTTPS on that phone remain unverified.

## E. Tab reuse and one bounded wait

`BrowserTools.kt`, `BrowserSession.kt`, `BrowserWaitCondition.kt` and `BrowserWaitLimits.kt` reuse the current tab unless the explicit Boolean flag is true. The original shipped spelling was `new_window`; the fix round advertises `new_tab` and retains Boolean `new_window` compatibility when used alone. On the old parent, omitted/false/true already passed; the real regression was malformed string `"true"` opening a tab. Wait accepts URL, selector and text, reports match or timeout, and observes the current SPA page instead of reloading it. The standard wait is 30 seconds, capped at 120; queue time is bounded too. The parent rejected URL-only waits, treated unreadable selector probes as matched, and let a WebView callback outlive its requested bound.

## F. Price and context window

`EndpointCatalog.kt`, `DeepSeekRates.kt`, `model-prices.tsv`, `SpendAccounting.kt`, `RunSpendLedger.kt`, `ContextMeter.kt` and the provider usage path apply metadata to the actual endpoint and model. For the exact [River deployment](https://docs.river.ai/guides/inference-models/), DeepSeek-V4.1-Flash-1017 has a 1,048,576-token window and [USD list rates](https://river.ai/) per million of $0.12 input, $0.0024 cached input, and $0.48 output. At 272,000 tokens its window shows about 26% used. [River's stream option](https://docs.river.ai/guides/inference/) requests the usage needed for the estimate. Manual/deployment limits still win, and unrelated gateways do not get River's price. Truly unknown windows leave a token-only context display. The fix round now labels a known subtotal when some calls cannot be priced. List estimates are not invoices, and missing provider prices are not guessed from another gateway.

**Parent:** all seven catalog/footer and both Compose tests failed. The prior UI hid River's denominator, showed placeholder text, and applied a publisher's price to an unrelated gateway. A separate scoped Kotlin/JUnit catalog and ledger run passed 40/40. The original mixed ledger retained known spend internally but the footer could still show an incomplete run estimate because compaction usage never entered the ledger. The fix round meters that usage and labels any remaining known subtotal separately.

## G. Why a goal paused

`GoalMemory.kt`, `ChatViewModel.kt` and `GoalUi.kt` distinguish a model pause from a user pause. The bar clips the model's reason for scanning; the existing details surface keeps the full reason. Old pauses without a recorded actor use a neutral label. Resume, clear, completion and round scheduling stay in the same flow.

**Parent:** the model's pause actor was null and the goal bar did not show the required reason or distinct user label. The Compose and serialization group went from 25/29 to 29/29. A separate three-test store-reopen group was 2/3 → 3/3, including the failed model-pause actor check. The model-completion control already passed.

## H. Address words become search

`BrowserUrlPolicy.kt`, `BrowserScreen.kt` and `BrowserTools.kt` share one classifier. Words become a Google search, a bare host becomes a site, an allowed full URL stays a URL, and rejected URLs are not sent to search. The direct agent route threw an invalid-address error on the parent; three existing classifier/policy controls passed.

## I. Open in the user's browser

`OpenInBrowserButton.kt`, `BrowserScreen.kt` and `LiveBrowserCard.kt` provide one tap from the tab strip and the chat preview. It opens the current HTTP(S) address with the default-browser intent. Nothing fires on render, the in-app view is unchanged, and browser automation cannot call the button. It accepts local previews, rejects non-web and credential-bearing addresses, and reports a missing handler. The parent lacked the one-tap controls on those surfaces, and its nested option used a Custom Tab. The four Compose/intent checks reproduced the missing or wrong behavior on the parent. Test real OEM default-browser and loopback reachability on a phone.

## J. Scoped, one-use browser file upload

`BrowserUploadTool.kt`, `BrowserUploadSource.kt`, `BrowserUploadStore.kt`, `BrowserUploadProvider.kt`, `BrowserUploads.kt`, `BrowserUploadInput.kt`, `BrowserSession.kt`, and `BrowserFilePicker.kt` implement `browser_upload(selector, paths)` for a live top-level file input. The tool accepts 1–8 files, with a 64 MiB aggregate limit. Sources are the open workspace and, for the coordinator, its own session inbox. Workers can read only workspace files. No raw URI, arbitrary absolute phone path, other-session inbox or external grant is accepted.

The approval names the page origin, the requested input and each file's name, size and MIME. Ask and Basic use the existing approval gate; Full YOLO uses its existing auto-approval. The file's SHA-256, size and metadata are checked again while streaming into private storage after approval. Changed bytes, a stale run/origin, or user control cancel the attempt. A matching chooser consumes it once; accept, single/multiple and capture rules are enforced before offering a URI. The user's own picker stays separate. Cancelled or expired attempts cannot spill into a later chooser, and recovered successful receipts are not replayed. If handoff may already have started, check the page before retrying. The result records files offered to the chooser, not site acceptance.

Accepted copies have a ten-minute lease for **new URI opens**, not a guaranteed disk-erasure deadline. The active cache limit is 32 files / 128 MiB. Process restart invalidates old URI references; orphan deletion is best effort. MIME is provider metadata or an extension fallback, not content inspection. An already-open read is not forcibly stopped by the lease expiry.

**Parent:** all 17 chooser/session cases and all nine dispatch cases failed on exact `0bc4de7b`: there was no agent upload dispatch, the user callback was declined, and the old replay path repeated the completed action. The same cases passed on the patch. The tool/store/budget run was 26/26, and there were 32/32 existing browser regressions in the engine sweep. The original 53-tool request’s **local estimator** returned **7,897** and **7,911** for the two fixtures, below the unchanged 8,000-token cap. These were not provider tokenizer measurements; see the fix-round values below.

**Device gap:** Android supplies no trusted frame identity in this callback. The one-use marker distinguishes ordinary unrelated chooser requests; the trust boundary is the approved page origin, which can forward bytes once it receives them. Verify actual hardware/WebView activation, chooser marker and MIME propagation, content URI consumption, user takeover, and site acceptance (for example on Kaggle) before release. JVM tests exercised simulated callbacks and reopened the staged bytes, not a live phone or site.

## Full branch verification

- **App:** `:app:testDebugUnitTest` ran 2,300 cases: **2,299 passed, one failed, zero skipped**. All A–J regression cases passed on the final integration. J ran 17 chooser, nine dispatch and five source/store checks. All three coordinator budget checks also passed.
- **Exception:** `ProviderEditorRequestsTest.signInChatGptPlanUsesEditorIdAndSkipsPersistWhenModelFetchFails` hit the unchanged five-second timeout during full runs. This symptom also occurred on the clean `0bc4de7b` parent in the prior fix-pack verification. In this job, the same isolated, unmodified test passed on the frozen exact parent, the pre-J app and the final A–J app. The source is unchanged and the full-run cause is unverified. It was not disabled or skipped.
- **Terminal:** `:terminal-emulator:testDebugUnitTest` passed 2/2, and the Linux native command-owner-death check passed.
- **Python:** `python3 -m unittest discover -s scripts -p 'test_*.py'` ran 115 cases: 114 passed, one skipped because the default host lacks the pair of shared-module builds required by that case, zero failed. Item D's separate real shared-extension CPython run passed all five Python cases. These independent runs are not added to the full totals.
- **Parent and correction runs:** Two app test-only overlays used exact parent `0bc4de7b` (41 and 29 cases, with overlaps); the per-item notes above distinguish true failures from existing-behavior controls. The initial integrated run also exposed a same-page modal wait and Android frame callback race, an A/B test fixture that did not execute the real wrapped command, and a tool catalog over its token budget. The subagents corrected the causes, not the hard limits. Final tests include the original browser behavior and the revised wrapped Bash fixture.
- **Environment:** Gradle 8.13, JDK 21, Android SDK 35, Robolectric, and source-linked JVM/host checks. `git diff --check` passed. No Android device suite or APK build was used.

## Commits and affected files

- **A** [`abb4c4c2292331b5a68f9965e9e93f945ab43e2b`](https://github.com/Kaiser0733/rivet/commit/abb4c4c2292331b5a68f9965e9e93f945ab43e2b) Use Termux transport status and shell exit separately
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt`, `app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxFileWait.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxResult.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxAgentResultTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxBridgeTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxFileWaitTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxResultReceiverTest.kt`
- **B** [`4cd2d53ad88f1a019bdb9d106108652fa1cab48d`](https://github.com/Kaiser0733/rivet/commit/4cd2d53ad88f1a019bdb9d106108652fa1cab48d) Run Termux in the verified, granted project folder
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxCommand.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxWorkspace.kt`, `app/src/main/java/com/kaiser/rivet/runtime/WorkspaceMirror.kt`, `app/src/main/java/com/kaiser/rivet/ui/provider/SettingsScreen.kt`, `app/src/test/java/com/kaiser/rivet/runtime/LocalTreeForTermux.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxBridgeTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedOutputTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedProjectTest.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxWorkspaceTest.kt`
- **C2/C5** [`57998255370b43172d144e5b33ebd6607a3e3ab4`](https://github.com/Kaiser0733/rivet/commit/57998255370b43172d144e5b33ebd6607a3e3ab4) Bound reader transfers across redirects and keep raw source intact
  - Files: `app/src/main/java/com/kaiser/rivet/browser/ReaderExtractor.kt`, `app/src/main/java/com/kaiser/rivet/browser/ReaderService.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserReaderLimitsTest.kt`
- **C4** [`0143b50b8c6d6c2528404283d7872c2c85bef8a9`](https://github.com/Kaiser0733/rivet/commit/0143b50b8c6d6c2528404283d7872c2c85bef8a9) Downsample browser previews and thumbnails before allocating their bitmaps
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserBitmapSize.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserDiet.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserSnapshotStore.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEngineRegressionTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserReaderLimitsTest.kt`
- **C1–C3** [`70535fd38e3043dc5274dd6d6fa89621c42e32a9`](https://github.com/Kaiser0733/rivet/commit/70535fd38e3043dc5274dd6d6fa89621c42e32a9) Choose one browser route and retire failed renderers before reuse
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserActionLock.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserModeDecision.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserNoticeCopy.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEngineRegressionTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserSourceSafetyTest.kt`
- **C3** [`1fca4068c9bec8922cf3b658832d8ffdc49f4077`](https://github.com/Kaiser0733/rivet/commit/1fca4068c9bec8922cf3b658832d8ffdc49f4077) Show renderer startup and death on the browser card
  - Files: `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserHost.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/LiveBrowserCard.kt`
- **D** [`9185c196400aa2b9ed7dc6e6651d3176a08874e3`](https://github.com/Kaiser0733/rivet/commit/9185c196400aa2b9ed7dc6e6651d3176a08874e3) Serialize toolchain setup and report broken Python preparations
  - Files: `app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt`, `app/src/test/java/com/kaiser/rivet/runtime/PythonPreparationFailureTest.kt`
- **D** [`86b1039f30183e5bbfd8735b863e819fc4b8e726`](https://github.com/Kaiser0733/rivet/commit/86b1039f30183e5bbfd8735b863e819fc4b8e726) Load sandbox TLS modules from the installed native directory
  - Files: `app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt`, `scripts/test_python_network_modules.py`, `toolchain/python-recipe.md`, `toolchain/src/main/assets/python-network/_rivet_native.py`, `toolchain/src/main/assets/python-network/_ssl.py`, `toolchain/src/main/assets/python-network/unicodedata.py`
- **H** [`2a41d23f0b5b697ad6b3efecc50b96c7f7bdb06b`](https://github.com/Kaiser0733/rivet/commit/2a41d23f0b5b697ad6b3efecc50b96c7f7bdb06b) Use the address bar's search rule for agent opens
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUrlPolicy.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUrlPolicyTest.kt`
- **C2** [`3402c65b788fc5c82dcab68780c47bdede84da55`](https://github.com/Kaiser0733/rivet/commit/3402c65b788fc5c82dcab68780c47bdede84da55) Bound browser preparation, driving queues and execution
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt`, `app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt`, `app/src/main/java/com/kaiser/rivet/agent/ProjectToolDeadline.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserWaitLimits.kt`, `app/src/test/java/com/kaiser/rivet/agent/BrowserDeadlineTest.kt`
- **E2** [`74fe10e50cc15df94c600620cf279007f98738ad`](https://github.com/Kaiser0733/rivet/commit/74fe10e50cc15df94c600620cf279007f98738ad) Wait on the current page's URL and DOM within one bound
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserWaitCondition.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserWaitContractTest.kt`
- **C1/C5/E1** [`82b99748e783f86355783c54a82293c171cd385e`](https://github.com/Kaiser0733/rivet/commit/82b99748e783f86355783c54a82293c171cd385e) Expose single-route opens, return reader text and reuse the current tab
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserPreviewTest.kt`
- **E1** [`a7be0267e4272a50590f6b11d3655d9636c1d190`](https://github.com/Kaiser0733/rivet/commit/a7be0267e4272a50590f6b11d3655d9636c1d190) Keep mock HEAD responses empty for repeated tab controls
  - Files: `app/src/test/java/com/kaiser/rivet/browser/BrowserPreviewTest.kt`
- **E2** [`9a1ae7e32847ba174759fd83df7e9f31f00683e6`](https://github.com/Kaiser0733/rivet/commit/9a1ae7e32847ba174759fd83df7e9f31f00683e6) Observe a live tab without rewinding a redirect
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserWaitContractTest.kt`
- **I** [`37d731049827c31b799945159aab36d70a21d2b8`](https://github.com/Kaiser0733/rivet/commit/37d731049827c31b799945159aab36d70a21d2b8) Hand the current page to the default browser on tap
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/OpenInBrowserButton.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/LiveBrowserCard.kt`, `app/src/main/res/drawable/ic_open_external.xml`, `app/src/test/java/com/kaiser/rivet/ui/browser/BrowserHandoffTest.kt`
- **I** [`ab346f0e56da4c3b63afb8cfb92c99fb21001ee9`](https://github.com/Kaiser0733/rivet/commit/ab346f0e56da4c3b63afb8cfb92c99fb21001ee9) Use the Robolectric application's public access method
  - Files: `app/src/test/java/com/kaiser/rivet/ui/browser/BrowserHandoffTest.kt`
- **B** [`ae8deb9ce0796248b0bdf2141b70592e73b223d0`](https://github.com/Kaiser0733/rivet/commit/ae8deb9ce0796248b0bdf2141b70592e73b223d0) Keep lost project access from falling back to Termux HOME
  - Files: `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TurnRunContext.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedProjectTest.kt`
- **E2** [`dccfbc2877eb5912d152120472d1fe0845dbe675`](https://github.com/Kaiser0733/rivet/commit/dccfbc2877eb5912d152120472d1fe0845dbe675) Measure network idle only when its page hook is active
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserWaitContractTest.kt`
- **F** [`38460f7655b3591b61b7ef708ccf9d2d9a319e53`](https://github.com/Kaiser0733/rivet/commit/38460f7655b3591b61b7ef708ccf9d2d9a319e53) Bundle provider-scoped token rates and context windows
  - Files: `THIRD_PARTY_NOTICES.md`, `app/src/main/resources/model-prices.tsv`, `scripts/generate_model_prices.py`, `scripts/test_model_prices.py`
- **F** [`7fb682c34ed37dff1c173319add7138ac056d8a4`](https://github.com/Kaiser0733/rivet/commit/7fb682c34ed37dff1c173319add7138ac056d8a4) Show the active endpoint's window and estimated run cost
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentProtocol.kt`, `app/src/main/java/com/kaiser/rivet/agent/RunSpendLedger.kt`, `app/src/main/java/com/kaiser/rivet/agent/SpendAccounting.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/chat/ContextMeter.kt`, `app/src/main/java/com/kaiser/rivet/provider/DeepSeekRates.kt`, `app/src/main/java/com/kaiser/rivet/provider/EndpointCatalog.kt`, `app/src/main/java/com/kaiser/rivet/provider/OpenAiCompatibleClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/Usage.kt`, `app/src/main/java/com/kaiser/rivet/subagent/SubagentPool.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/ContextMeter.kt`, `app/src/main/java/com/kaiser/rivet/ui/provider/SettingsScreen.kt`, `app/src/test/java/com/kaiser/rivet/agent/RunSpendLedgerTest.kt`, `app/src/test/java/com/kaiser/rivet/agent/SpendAccountingTest.kt`, `app/src/test/java/com/kaiser/rivet/chat/CatalogFooterContractTest.kt`, `app/src/test/java/com/kaiser/rivet/chat/ChatViewModelTest.kt`, `app/src/test/java/com/kaiser/rivet/provider/EndpointCatalogTest.kt`, `app/src/test/java/com/kaiser/rivet/subagent/SubagentPoolTest.kt`, `app/src/test/java/com/kaiser/rivet/ui/chat/CatalogContextMeterUiTest.kt`
- **G** [`a8bafece09c888f64a98fe2460826b02096aa08f`](https://github.com/Kaiser0733/rivet/commit/a8bafece09c888f64a98fe2460826b02096aa08f) Show why the agent paused a goal
  - Files: `app/src/main/java/com/kaiser/rivet/agent/GoalMemory.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/GoalUi.kt`, `app/src/test/java/com/kaiser/rivet/agent/GoalPauseStateTest.kt`, `app/src/test/java/com/kaiser/rivet/chat/ChatViewModelTest.kt`, `app/src/test/java/com/kaiser/rivet/ui/chat/GoalUiTest.kt`
- **C3/C5** [`565ce6c884f7a3be44eb9e4e585787afaf5ff9be`](https://github.com/Kaiser0733/rivet/commit/565ce6c884f7a3be44eb9e4e585787afaf5ff9be) Report the selected reader page and memory refusal accurately
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserNoticeCopy.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEngineRegressionTest.kt`
- **C3** [`b163329a07b5e7026901fdb3c08306ccb41a2b59`](https://github.com/Kaiser0733/rivet/commit/b163329a07b5e7026901fdb3c08306ccb41a2b59) Guard renderer-free browser cards and stopped previews
  - Files: `scripts/test_improvements.py`
- **F** [`5b8d91d6b20dea9c64ac130dd0ef3739d9afd7c9`](https://github.com/Kaiser0733/rivet/commit/5b8d91d6b20dea9c64ac130dd0ef3739d9afd7c9) Keep a partial run subtotal out of the footer and recovery
  - Files: `app/src/main/java/com/kaiser/rivet/agent/RunSpendLedger.kt`, `app/src/main/java/com/kaiser/rivet/agent/SpendAccounting.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/storage/SpendStore.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt`, `app/src/test/java/com/kaiser/rivet/agent/MixedSpendContractTest.kt`, `app/src/test/java/com/kaiser/rivet/agent/SpendAccountingTest.kt`, `app/src/test/java/com/kaiser/rivet/storage/SpendStoreTest.kt`, `scripts/test_fix_round.py`
- **C2** [`06b3ff0fecec5e467d341702eefd502d923c3063`](https://github.com/Kaiser0733/rivet/commit/06b3ff0fecec5e467d341702eefd502d923c3063) Allow live target checks to finish before browser approval
  - Files: `app/src/main/java/com/kaiser/rivet/agent/ProjectToolDeadline.kt`, `app/src/test/java/com/kaiser/rivet/agent/BrowserDeadlineTest.kt`
- **A/B** [`be55a3a6bb5e12b54a314eb2534af18e50904b15`](https://github.com/Kaiser0733/rivet/commit/be55a3a6bb5e12b54a314eb2534af18e50904b15) Run Termux regression tests through the wrapped command
  - Files: `app/src/test/java/com/kaiser/rivet/runtime/TermuxAgentResultTest.kt`
- **Shared budget** [`26daf284a1f08d94886329edacdfe682d5c53a84`](https://github.com/Kaiser0733/rivet/commit/26daf284a1f08d94886329edacdfe682d5c53a84) Fit browser and Termux guidance inside the coordinator budget
  - Files: `app/src/main/java/com/kaiser/rivet/agent/ToolGuidance.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/runtime/PhoneIntents.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/test/java/com/kaiser/rivet/chat/CoordinatorBudgetTest.kt`
- **C2/C3** [`193345b0276b82bcdbdf1a4b18a66e5b262b4327`](https://github.com/Kaiser0733/rivet/commit/193345b0276b82bcdbdf1a4b18a66e5b262b4327) Keep live browser actions responsive across navigation
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEvalSessionTest.kt`
- **C2/C3** [`eb76be422fbc619e7fcb5731669bbde5992d2ffe`](https://github.com/Kaiser0733/rivet/commit/eb76be422fbc619e7fcb5731669bbde5992d2ffe) Check loopback status from a worker without leaving a frame loop
  - Files: `app/src/test/java/com/kaiser/rivet/browser/BrowserEvalSessionTest.kt`
- **J** [`a4f09fd1abf9d8f25c89f1feb03feb5a6b1ac500`](https://github.com/Kaiser0733/rivet/commit/a4f09fd1abf9d8f25c89f1feb03feb5a6b1ac500) Bind a one-use file chooser to the approved page and browser turn
  - Files: `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploadInput.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploads.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserFilePicker.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserHost.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUploadChooserTest.kt`
- **J** [`26423a131317231febeec385face16898a2a59c3`](https://github.com/Kaiser0733/rivet/commit/26423a131317231febeec385face16898a2a59c3) Serve bounded snapshots of workspace and inbox uploads privately
  - Files: `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploadProvider.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploadSource.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploadStore.kt`, `app/src/main/java/com/kaiser/rivet/workspace/SafWorkspace.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUploadStoreTest.kt`
- **J** [`d1c1bcaaa6daca3ee6b3b5cab6458ee75e41fce0`](https://github.com/Kaiser0733/rivet/commit/d1c1bcaaa6daca3ee6b3b5cab6458ee75e41fce0) Approve and dispatch uploads on their owning browser turn
  - Files: `app/src/main/java/com/kaiser/rivet/agent/AgentActivityProjection.kt`, `app/src/main/java/com/kaiser/rivet/agent/AgentProtocol.kt`, `app/src/main/java/com/kaiser/rivet/agent/ProjectToolDeadline.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUploadTool.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/ChatProcessGroups.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserToolsTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUploadDispatchTest.kt`, `app/src/test/java/com/kaiser/rivet/chat/CoordinatorBudgetTest.kt`

## Device verification still needed

Walk the common flow on the target phone: run a warning-producing Kaggle CLI command in installed Termux; create, run and read a script through a selected shared project; test storage permission revocation; time a slow open and a raw open; kill or starve its real renderer; watch one job with `browser_wait_for`; sign in or hand a local preview to the phone's default browser by tapping; verify a CSV chooser offer and refusal of a PNG for CSV-only input, let a staged upload expire, and confirm Android Python HTTPS works without weakened TLS. No physical phone, Kaggle account, APK build, release, PR or merge was used. No companion-app or vanish/lag changes are included.

## FIX ROUND — audit findings B, C, D, E, F, H and I

Continues the same branch at `7419d0c126db6c7f8cfa162a1e851f143a6e1c4f`. All implementation and repository test changes in this round were written by five GPT-6.2 Astra subagents at max reasoning after the cloud computer was attached. A sixth Astra subagent independently ran the integrated verification. Maki coordinated, integrated, reviewed, prepared the report and published through the connector. There is no merge, rebase, version/updater change, APK, release or pull request in this round.

### Per-item changes and exact-parent evidence

**B. Shared workspace.** Overlapping grants are locked and invalidated together. The nested-grant fixture writes the same-length bytes with mtime restored, and the very next sandbox command sees the new bytes even when the Termux script exits nonzero. Direct results label `workspace_path`/`file_tool_root`; staged results label the shared root `workspace`. `RIVET_WORKSPACE` is exported to the command. For directly inaccessible writable SAF folders, the bridge stages the selected working directory in Termux private storage and synchronizes verified changes back, without granting wider storage access. Complete incoming data and current provider fingerprints are checked before writeback; failures identify retained recovery copies rather than returning an empty or apparently shared directory. No automatic merge or transaction across files is claimed. **Narrow:** 128 entries, 32 KiB file bytes, 8 KiB names, 96 KiB wire, 20-second provider bounds, Python 3 in installed Termux, at most 3 retained copies before refusing a new one. Large datasets, inaccessible/unlistable/immutable trees, links and special files or unsupported object/metadata replacements are not round-tripped. Those cases fail explicitly. A concurrent provider can still reject or change during incremental writes; the report and retained Termux private copy allow recovery. Installed Termux, actual SAF providers/Android UIDs and Binder behavior remain device checks. The same seven-class Termux suite ran 50 tests on each pin: 39 pass/11 fail/0 skip → 50 pass/0 fail/0 skip. `TermuxSharedProjectTest.nestedGrantIsFreshForTheNextSandboxCommandEvenOnShellFailure` returned `first` instead of `again` on baseline. `aCopiedOpaqueAliasRefreshesTheCachedProjectEvenWithoutAnActiveProject` verifies two provider authorities over the same backing file, with a second Bash/Python-backed call; it separately failed before the final cache-generation fix even when that predecessor already offered opaque copy-back (15/16 → 16/16 in class). Other tests cover dirty mirrors, stale providers, truncated returns, unsupported sizes, shell failure and recovery without deleting checkout siblings.

- [`219964d6`](https://github.com/Kaiser0733/rivet/commit/219964d6c2c3125b38c82aac48610694b88a53bc) Stage bounded SAF checkouts in private Termux storage
  - `app/src/main/java/com/kaiser/rivet/runtime/TermuxCommand.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxFolderCopy.kt`, `app/src/main/resources/com/kaiser/rivet/runtime/termux_checkout.py`
- [`3b2aa0b1`](https://github.com/Kaiser0733/rivet/commit/3b2aa0b121fbd5e0a38ec3a0e9737df1375090e7) Guard overlapping Termux grants and sync opaque folders
  - `app/src/main/java/com/kaiser/rivet/agent/AgentToolError.kt`, `app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/WorkspaceMirror.kt`, `app/src/test/java/com/kaiser/rivet/runtime/LocalTreeForTermux.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedProjectTest.kt`
- [`77d77134`](https://github.com/Kaiser0733/rivet/commit/77d77134380f2e0b41ef0b61c8c51e1b9c0458cc) Keep private checkout siblings and refresh reopened local grants
  - `app/src/main/java/com/kaiser/rivet/runtime/RuntimeController.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxFolderCopy.kt`, `app/src/main/java/com/kaiser/rivet/workspace/SafWorkspace.kt`, `app/src/main/resources/com/kaiser/rivet/runtime/termux_checkout.py`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedProjectTest.kt`
- [`9237269b`](https://github.com/Kaiser0733/rivet/commit/9237269bb97f067fbc6c90e4dc36e59e97e47361) Refresh opaque provider aliases after private copy-back
  - `app/src/main/java/com/kaiser/rivet/runtime/TermuxBridge.kt`, `app/src/main/java/com/kaiser/rivet/runtime/TermuxFolderCopy.kt`, `app/src/main/java/com/kaiser/rivet/runtime/WorkspaceMirror.kt`, `app/src/test/java/com/kaiser/rivet/runtime/TermuxSharedProjectTest.kt`

**C. Browser errors and raw text.** Refused, denied or timed-out browser work now shows **Stopped** with the reason for the owning browser run, not **Done**. A successful next call clears the prior error; unrelated chat/run results cannot retarget the card. A blank response returns one readable empty chunk, whitespace remains readable, and explicitly requested text types including XML return source; auto HTML still uses readable text. The 20-second whole-body limit was preserved (24-byte 1 B/s local fixture timed out at 20,012 ms on baseline, 20,003 ms fixed). `BrowserEngineRegressionTest` witnesses `aRefusedActionStopsTheReaderCardUntilTheNextSuccessfulAction`, `rawWhitespaceAndZeroBytesAreBothReadableChunks`, and `anExplicitTextReaderReturnsSourceRatherThanArticleText` failed on baseline (card Done/no chunks/extracted Job), then passed. The class went 9/12 → 12/12 and four reader-limit controls passed both sides. Real handset RAM and renderer behavior remain unverified.

- [`0cabf09c`](https://github.com/Kaiser0733/rivet/commit/0cabf09c77d9356759d387b943855ea78016b908) Stop the browser card on refused tool actions
  - `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/subagent/WorkerRunner.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserCardRefusalTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEngineRegressionTest.kt`
- [`18fb69fd`](https://github.com/Kaiser0733/rivet/commit/18fb69fd8b6a7c9702a4a4d7655407a5430e47e5) Keep empty chunks and explicit text responses as source
  - `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/ReaderExtractor.kt`, `app/src/main/java/com/kaiser/rivet/browser/ReaderService.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserEngineRegressionTest.kt`

**D. Python load latch.** The parent `Toolchain` owns per-run, per-module kernel permits independent of a child’s best-effort status file. A child consumes its module permit before native loading and returns it only on a verified successful load. A failed/killed first loader can’t silently reopen the permit for a later child; a busy child has a bounded wait and doesn’t permanently latch a healthy module. Normal new-run reset, stale handle rejection and separate modules were tested. With the actual Kotlin-prepared Linux CPython farm and an unwritable status directory, the first failure named the broken `_ssl` library and write-permission error on both pins. After the library was restored, the next two children exited 0/0 on the old code but 1/1 on the fix, with native load attempts 3 → 1 over all three children. `PythonNetworkModulesTest.test_unwritable_marker_does_not_let_the_next_child_retry` plus three new lifecycle tests give 5 pass/4 fail/0 skip → 9/9 in shared-extension Python. Eleven Kotlin preparation controls passed both pins. Three local OpenSSL MemoryBIO checks on each pin preserved certificate trust and hostname validation. Production Android Python/HTTPS and phone memory pressure were not verified.

- [`ac5ada07`](https://github.com/Kaiser0733/rivet/commit/ac5ada0749c6f5b59a83b9268ee827bf0858a6f7) Keep Python native load permits alive across sandbox commands
  - `app/src/main/java/com/kaiser/rivet/runtime/PythonRunPermits.kt`, `app/src/main/java/com/kaiser/rivet/runtime/Toolchain.kt`, `scripts/test_python_network_modules.py`, `toolchain/python-recipe.md`, `toolchain/src/main/assets/python-network/_rivet_native.py`

**E. Tab flag and selector wait.** `browser_open` advertises `new_tab` (default false); one legacy Boolean `new_window` is accepted for compatibility if supplied alone. Strings and supplying both keys are rejected before navigation. The unchanged predecessor preview slice passed 5/5 with the compatibility behavior. `BrowserPreviewTest` went 3/6 → 6/6 (default plus canonical new tab, string invalid and conflicting flags). `BrowserWaitContractTest.aSelectorIsPresentUntilItsLastVisibleMatchDisappears` failed with a hidden first match on baseline and passes after checking all visible matches (class 6/7 → 7/7). Exact generated JavaScript with 16 synthetic DOM/URL/text combinations was 13/16 → 16/16. No native WebView timing or real site was used.

- [`7d2369dc`](https://github.com/Kaiser0733/rivet/commit/7d2369dc9b441d82880f35cb3b2f690781331a39) Check all wait matches and advertise the new_tab flag
  - `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserTools.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserPreviewTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserWaitContractTest.kt`, `app/src/test/resources/browser/wait-dom.cjs`

**F. Spend and metadata.** Billed summary and main usage goes through the same per-call meter; title and worker paths use the accounting for the run that made the call, and late responses cannot be folded into a later unrelated run. The River fixture main+summary now totals $0.00336, not $0.00168. Labeled known spend remains visible when any other call is unknown; it is not advertised as the total. Confirmed zero rates are priced at $0. Registered eight exact River deployment IDs incl. GLM-5.3 and three published-free Z.ai models; checked 707 scope/ID pairs in 17 included source scopes. Ten exact Sarvam chat routes get context where published but INR prices are not converted. For River GLM‑5.3 use the [deployment context](https://docs.river.ai/guides/inference-models/) and [public billing feed](https://console.river.ai/api/public/pricing): 1,048,576 tokens and USD $1.12 input / $0.13 cached / $3.52 output per million; the marketing comparison lists $0.208 cached. No actual provider API charges, private rates or billing invoices were checked. The `CompactionSpendTest.summaryAndReplyBothAppearInTheRunCost`, `RouteSpendTest.riverGlmUsesItsDeploymentWindowAndInferenceRates`, and `RouteSpendTest.publishedFreePreservesThePaidTotalWithoutAManualPrice` witnesses all failed on baseline and passed after. The same targeted audit group went 1 pass/15 fail → 16/16; wider JVM/Robolectric 162/162 green includes this subset. The predecessor-green mixed paid/free display omitted title billing entirely, so the priced-zero ledger witness provides the real red. Tests cover a second turn, delayed title, failed/length-cut compaction, malformed tool data with final billed usage, and interrupted streams lacking final usage. Pricing scripts passed 6/6. The follow-up changes the Python source-contract check to match the new validated formatter rather than expecting the removed predecessor string; actual amounts are asserted by the UI/ledger suites.

- [`3712b84a`](https://github.com/Kaiser0733/rivet/commit/3712b84a6f98d4fd95973444447bf8c0d43e9294) Register River inference rates and distinguish published free routes
  - `app/src/main/resources/model-prices.tsv`, `app/src/test/java/com/kaiser/rivet/agent/RouteSpendTest.kt`, `scripts/generate_model_prices.py`, `scripts/test_model_prices.py`
- [`4ea00ea9`](https://github.com/Kaiser0733/rivet/commit/4ea00ea90e19bed7209e3907111f8ae265d1ae7e) Show known spend without calling a partial subtotal the run cost
  - `app/src/main/java/com/kaiser/rivet/agent/RunSpendLedger.kt`, `app/src/main/java/com/kaiser/rivet/agent/SpendAccounting.kt`, `app/src/main/java/com/kaiser/rivet/storage/SpendStore.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt`, `app/src/test/java/com/kaiser/rivet/agent/MixedSpendContractTest.kt`, `app/src/test/java/com/kaiser/rivet/storage/SpendStoreTest.kt`
- [`ce40149c`](https://github.com/Kaiser0733/rivet/commit/ce40149cf017ff97efec16a0a34ada2800ffb048) Meter provider responses once, against the run that sent them
  - `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`, `app/src/main/java/com/kaiser/rivet/provider/AnthropicClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/GeminiClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/MeteredCalls.kt`, `app/src/main/java/com/kaiser/rivet/provider/OpenAiCompatibleClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/ProviderError.kt`, `app/src/main/java/com/kaiser/rivet/subagent/WorkerRunner.kt`, `app/src/test/java/com/kaiser/rivet/chat/CompactionSpendTest.kt`, `app/src/test/java/com/kaiser/rivet/ui/chat/RunSpendFooterUiTest.kt`
- [`22e3fdd2`](https://github.com/Kaiser0733/rivet/commit/22e3fdd265cecb2357ae9b58defbdab2053b3f99) Link the direct model catalog rates and deployment windows
  - `THIRD_PARTY_NOTICES.md`
- [`1d912962`](https://github.com/Kaiser0733/rivet/commit/1d912962c8ac2b9b0c2fb2bd1a9a8ec9012fa09a) Keep final usage when the stream or tool reply is rejected
  - `app/src/main/java/com/kaiser/rivet/provider/AnthropicClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/GeminiClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/MeteredCalls.kt`, `app/src/main/java/com/kaiser/rivet/provider/OpenAiCompatibleClient.kt`, `app/src/main/java/com/kaiser/rivet/provider/ProviderError.kt`, `app/src/test/java/com/kaiser/rivet/chat/CompactionSpendTest.kt`
- [`683e9830`](https://github.com/Kaiser0733/rivet/commit/683e9830d4f047fb46ff3274bf1e0f2d1305719c) Check the shared spend formatter in both chat footer paths
  - `scripts/test_fix_round.py`

**H. Browser address input.** Ordinary colon labels and search operators go to Google; bare valid internationalized hosts navigate to their nontransitional IDNA encoding. Full allowed ASCII HTTP(S) URLs keep spelling and escaping, while rejected URL-like input never falls back to search. In the same checked-in classifier/preflight + typed Compose/IDN slice, 20 passed/7 failed/0 skipped on baseline and 27 passed/0 failed/0 skipped after. The separately replayed browser-tool fixture was 6/7 → 7/7, including two sequential search/navigation attempts and repeated rejects that never launched the renderer. No physical WebView or live target visit was used. Checked-in witnesses live in `BrowserUrlPolicyTest`, `BrowserIdnTest`, and `BrowserUrlFieldUiTest`. Safe malformed URL and unmodified full-URL controls were also exercised.

- [`faec9221`](https://github.com/Kaiser0733/rivet/commit/faec92215577432dffcffd1cc219b9358700eb51) Classify colon searches without losing URL and IDN boundaries
  - `app/src/main/java/com/kaiser/rivet/browser/BrowserOpenPreflight.kt`, `app/src/main/java/com/kaiser/rivet/browser/BrowserUrlPolicy.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserIdnTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUrlFieldUiTest.kt`, `app/src/test/java/com/kaiser/rivet/browser/BrowserUrlPolicyTest.kt`

**I. External browser.** Committed visual history updates refresh the displayed URL, while callbacks from an unrelated reader view do not. Both buttons resolve the visible page on the user's tap, and nothing launches on render; rejected live URLs stay rejected. `BrowserHandoffTest.historyOnlyNavigationHandsOffTheLivePathOnEachTap` and `.historyUpdatesFollowTheVisualPreviewButNotAnUnrelatedReaderCard` failed on baseline (opened old /dataset) and passed after (`/dataset/results`, including on a second navigation); class 4/6 → 6/6. This uses Robolectric with explicit renderer callbacks. Real Android browser resolution and localhost reachability remain device checks.

- [`7fe93a9a`](https://github.com/Kaiser0733/rivet/commit/7fe93a9ad9316ace688c696c37ebbba9ab923a1c) Hand off the displayed page on tap after history changes
  - `app/src/main/java/com/kaiser/rivet/browser/BrowserSession.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt`, `app/src/main/java/com/kaiser/rivet/ui/browser/OpenInBrowserButton.kt`, `app/src/main/java/com/kaiser/rivet/ui/chat/LiveBrowserCard.kt`, `app/src/test/java/com/kaiser/rivet/ui/browser/BrowserHandoffTest.kt`

### Full-suite results on the exact final code/test tree

The final fresh offline Gradle run used Gradle 8.13, JDK 21, Android SDK 35, NDK r27c and Robolectric. A cloud reset interrupted an earlier run after compilation; it produced no complete Android totals and is not counted. The final run used a restored checkout whose 1,020 tracked file bytes/modes matched Git tree `f3b6e5e67a92b0c344715bb3f28bdcb3bca448f5`. The published code/test tree was verified against the same tree. This documentation commit changes only this report.

| Suite | Ran | Passed | Failed | Skipped |
|---|---:|---:|---:|---:|
| `:app:testDebugUnitTest` (378 XML suites) | 2,343 | 2,343 | 0 | 0 |
| `:terminal-emulator:testDebugUnitTest` | 2 | 2 | 0 | 0 |
| Python discovery, default CPython | 121 | 119 | 0 | 2 |
| Python discovery, shared-extension CPython | 121 | 121 | 0 | 0 |
| Linux native command-owner-death check | 1 | 1 | 0 | 0 |

The second Python run exercised both skipped shared-extension checks. Do not add the runs together. The historical provider sign-in timeout case passed. A transport/lockout controls, G goal pause/rounds/cold reopen and J chooser/dispatch/store controls passed in that app total. A/G/J behavior was not changed; C's general refused-action card indication can also apply to an upload error, without changing J upload staging or delivery.

- [`b430133b`](https://github.com/Kaiser0733/rivet/commit/b430133b49fdc7fe97854f1e4c1fe7156acfadfc) Refresh integrated coordinator budget fixtures
  - `app/src/test/java/com/kaiser/rivet/chat/CoordinatorBudgetTest.kt`
  - The two exact fixture counts changed because the B description and E schema got shorter. All three budget checks were run again and passed: 53 tools, **7,872** and **7,886** estimated tokens. The **8,000** limit stayed unchanged.

### Honest gaps

The installed Termux + OEM storage/SAF walk, real opaque providers and real file transfer/Binder limits need a phone (opaque fallback is specifically not for large datasets). No measured renderer PSS/low-memory survival, native WebView ordering, handset default-browser resolution, Android Python loader/HTTPS under pressure, native upload URI/chooser or live Kaggle acceptance was verified. Provider accounting was tested using fixtures and published rates, not live paid calls or invoices. The checked-in focused red/green runs above and the full-suite totals are distinct and not additive.

## SCROLL FIX · long-session transcript

Branch: `fix/scroll-glitch` from exact `2484796dbdec3f9b52aa95c81c90d1cb394d5e5e`. The actual phone symptom was reported by Kaiser on 2.2.0 / 43. No handset run, version change, APK, release, PR or merge was performed for this fix. GPT-6.2 Astra subagents at max reasoning wrote implementation and tests after the cloud computer was attached. Maki coordinated and reviewed.

### Root cause and proof

This was not a missing SQLite range. The durable timeline could supply the rows, but `ChatViewModel` replaced the display with each capped history page and capped the separate live list as events arrived. `MessageList` replaced its input with a fresh, nonstreaming projection for each page, used page-local identities and jumped to a page edge. A page landing entirely inside a long tool turn had no user prompt and collapsed its tool rows, so there were no message bodies between the paging controls. Separately, new live process data or completing a turn auto-collapsed details above the bottom, shifting content the reader was already looking at. The exact-parent SQL/reducer and Compose tests reproduced these mechanisms. An estimated-height placeholder was not needed to explain the observed blank.

- In the real SQLite → ChatViewModel → Compose walk, the reader's `Move 0` had a measured position of 76 px. On parent it disappeared when the older page arrived; the visible labels were literally **Earlier messages / Tools / Newer messages / Jump to latest**. With the fix the row stayed at exactly 76 px.
- In the live reducer + Compose check, `Move 9` was at 86 px. Forty below-viewport events on parent removed it from the visible list; with the fix it remained at exactly 86 px. Separately parent kept only 100 of 480 events; the same append test now preserves all 480.
- At the durable seam parent remained at 100 visible events after an older-page request, swapping instead of extending. The final repro uses 473 distinct persisted messages across long reasoning/answer rows, short turns and a 300-event tool stretch. Resident page-ins are 100 → 401 → 473, in order with no duplicates. The full list was recoverable on reopening, and explicit jump-to-latest showed the bottom.
- In the Compose process-detail checks a visible `old.txt` detail disappeared on parent both after a new tool below and after completion. The fixed witnesses require the same semantic row, pixel position, key and height. A last-page test found an additional 76→80 px shift on an early candidate when the pager was replaced at the same list index; the final implementation pins the measured position. On exact parent that same row vanished before any post-load pixel could be measured. A separate 210-answer fixture lost its prompt on parent and kept both prompt and open tool detail anchored with the fix. A nested reasoning detail that disappeared as another tool joined the same live group was also stabilized by keeping its fold keyed to a fixed event rather than the changing group content.
- Manual compaction had also reloaded the capped tail after disk trimming and removed already viewed assistant rows. The view now retains those rows during the current visit, even when already-covered rows may legitimately be purged from disk by existing retention rules. The scroll fix neither changes retention nor recreates entries that were already deleted.

### What changed

The open session has one chronological view. Keyset paging uses the oldest event it actually displays and prepends earlier rows without eviction during reading. A normal request targets 100 rows but extends back to the owning turn instead of orphaning a tool stretch; SQLite reads in bounded 64-record batches. The UI uses stable event identities, preserves measured message/pixel anchors through pagination, and no longer follows the bottom or collapses the reader's tool details just because a run below changes. Users can still explicitly jump to the latest. Visible content is retained during in-view notices/compaction instead of being refreshed from the capped tail. For durable notices discovered after live display starts, the existing event is inserted at its proper transcript position rather than duplicated or silently lost. Real SQLite/VM controls caught a misplaced image warning and a missing uncertain-tool receipt in the first resident candidate; both now match the saved timeline without altering tool recovery or image handling. A sparse alias map preserves row identity only for rows whose display positions change. The storage changes here are the read/cursor/projection path needed for the bug, not the schema or deletion/model context policy.

### Memory and device limits

During one open view the additional retained transcript scales with the distinct rows loaded or appended and their content, rather than copies for each scroll revisit. Compose still composes lazily; an update can temporarily copy lists of references and read a whole enclosing turn. There is no new global cache of every opened session. The existing current/last run owner may stay resident. This is **not a fixed maximum for arbitrarily large histories**.

On the exact synthetic 473-row live ViewModel fixture, JVM graph walking measured **12,504 → 120,640 → 1,463,776 bytes** reachable from the transcript list after page-ins; serialized bytes were **3,581 → 33,894 → 1,365,960**. A separate host model measurement including the decoded rows plus UI projection caches and row metadata was about **1.64 MB** at 473 events. These are host observations, not Android heap, PSS or real-device peak use. They exclude actual Compose/native layout, text/image compilation, ephemeral updates, separate live model context and process overhead.

Kaiser's original low-RAM handset still needs a real slow drag, a fast fling, streaming below, explicit return to bottom, and reopen followed by paging. Check the same visible line, no blank gap or duplicates, and actual memory/frame pacing. The public Compose anchor request can interrupt a fling at a newly loaded boundary; exact host pixel preservation is not a claim of unchanged phone momentum. The separately reported Python `unicodedata` reservation and browser renderer-memory issues are observed only, not fixed here.

### Test receipts

| Run | Passed | Failed | Skipped |
|---|---:|---:|---:|
| Real Gradle `:app:testDebugUnitTest`, final tree (388 JUnit XML suites) | **2,381** | 0 | 0 |
| Real Gradle `:terminal-emulator:testDebugUnitTest`, final tree | **2** | 0 | 0 |
| Python discovery, default host | **123** | 0 | 2 |
| Python discovery, shared-extension CPython 3.12.16 | **125** | 0 | 0 |

The full offline Android test command exited 0 in 10m57s, with both tasks executed. It used exact code/test tree `26b5b609cd80578fe6e3b49f63dd838bf61bd764`. Both default-host Python skips ran and passed with the shared extensions. These are alternate Python invocations, not additive. No Gradle assemble or physical phone run.

Exact-parent behavioral receipts: the initial parent JUnit batch had **11 run, 9 behavioral failures, 2 passing controls**, no errors or skips. Later, the exact same final `MonsterViewportTest` file on parent and fixed production sources was **2 pass / 5 fail → 7/7 pass**, none skipped. Some of those tests overlap the earlier batch; do not add them to one another or to the full-suite totals. Actual parent assertions failed on missing visible nodes or missing retained messages, not on a compiler/harness failure. Stable/tall answer and explicit bottom controls that already worked on parent were not promoted to parent failures. An interim full app run found one fixture-mount failure (2,377/2,378 passed), and the harness was corrected to mount with the production session key; the corrected parent lost the same visible prompt on a real prepend. The report excludes interrupted runs from totals.

Named same-source witnesses include `ScrollResidencyTest.aToolBurstDoesNotEvictTheRowUnderTheReader`, `ScrollGlitchJiTTest.aSlowDragAcrossAToolOnlyPageKeepsTheSameTextAtTheSamePixel`, `.streamingBelowTheReaderNeitherEvictsTheirTextNorLeavesAGapAtLatest`, and `.reopeningFromHistoryCanReadEveryStoredEventInOrderIncludingIdenticalRows`. `MonsterViewportTest` independently covers both prepends (including the last page), new tool/completion below, and a nested thought whose group grows. Genuine parent failures were re-run on fixed. Existing manual-compaction, stored-warning and uncertain-tool-receipt controls remain exercised; the latter two exposed intermediate failures that did not ship.

### Code/test commits (chronological)

- [`e3bd3e62`](https://github.com/Kaiser0733/rivet/commit/e3bd3e625280d83a2a114b6302d19a812a34ad50) Keep one contiguous transcript as history loads and the run advances
- [`ec72f60e`](https://github.com/Kaiser0733/rivet/commit/ec72f60ee6a06ee3dab14a2a66fd401bde7ba3b2) Keep the next history request ready and count turn offsets in SQLite
- [`fd1b2780`](https://github.com/Kaiser0733/rivet/commit/fd1b2780366c1d56dec4698cc00aa28cc41de221) Guard viewed history while compaction prunes durable rows
- [`39bc7ea1`](https://github.com/Kaiser0733/rivet/commit/39bc7ea180af220df2ac2dc5ae06a9157109813a) Guard additive compaction notices rather than a destructive tail reload
- [`78cd43d7`](https://github.com/Kaiser0733/rivet/commit/78cd43d73637c6a842b4b61da50facdc3c67ea92) Anchor history to the visible message and preserve a detached reader’s process rows
- [`2909c3f1`](https://github.com/Kaiser0733/rivet/commit/2909c3f1f8e056746e437666eddda738fe5a2192) Rejoin the live view only on a gesture toward latest or an explicit jump
- [`4b8c56f9`](https://github.com/Kaiser0733/rivet/commit/4b8c56f9064543997a91c6369e7d7682dc05d03c) Walk a monster transcript through SQLite, reopening and a real Compose viewport
- [`5bb2f7aa`](https://github.com/Kaiser0733/rivet/commit/5bb2f7aa700acb68d10460af5a9c076e8a4ce9bd) Check timeline notices through the durable cursor reader
- [`3b8ca39b`](https://github.com/Kaiser0733/rivet/commit/3b8ca39bf1af84a9786e1e5438b15009c9273197) Guard jumping to the last row without swapping history
- [`9bc0487f`](https://github.com/Kaiser0733/rivet/commit/9bc0487fd35311204aff19aea97b90a43995a320) Keep the reading pixel when the final page replaces its button
- [`b8f71ec3`](https://github.com/Kaiser0733/rivet/commit/b8f71ec314b82c96dc6ec518d4c2baa48a868482) Keep late stored warnings and receipts at their original turn
- [`add6583c`](https://github.com/Kaiser0733/rivet/commit/add6583cb50cd251e2ad7b90ee25df2dbdb11788) Retain bubble identities when a stored row arrives before a pending send
- [`d55273ff`](https://github.com/Kaiser0733/rivet/commit/d55273ff45cda491a17c3f03a72b250b804ec56e) Keep expanded thinking open when its tool group grows
- [`078c5088`](https://github.com/Kaiser0733/rivet/commit/078c50888aa8676656b6d99882c95ef7a8546d42) Verify the reader can still close and reopen the nested thought

### Changed code and test files

- `app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`
- `app/src/main/java/com/kaiser/rivet/chat/SessionRun.kt`
- `app/src/main/java/com/kaiser/rivet/chat/TranscriptWindow.kt`
- `app/src/main/java/com/kaiser/rivet/storage/CodingSessions.kt`
- `app/src/main/java/com/kaiser/rivet/storage/TranscriptPage.kt`
- `app/src/main/java/com/kaiser/rivet/ui/chat/ChatScreen.kt`
- `app/src/main/java/com/kaiser/rivet/ui/chat/TranscriptBody.kt`
- `app/src/test/java/com/kaiser/rivet/chat/ChatViewModelTest.kt`
- `app/src/test/java/com/kaiser/rivet/chat/ScrollResidencyTest.kt`
- `app/src/test/java/com/kaiser/rivet/chat/TranscriptWindowTest.kt`
- `app/src/test/java/com/kaiser/rivet/storage/TranscriptPagingTest.kt`
- `app/src/test/java/com/kaiser/rivet/ui/chat/MonsterViewportTest.kt`
- `app/src/test/java/com/kaiser/rivet/ui/chat/ScrollGlitchJiTTest.kt`
- `app/src/test/java/com/kaiser/rivet/ui/chat/TranscriptScrollTest.kt`
- `scripts/test_fix_round.py`
- `scripts/test_improvements.py`
- `scripts/test_manual_compact.py`

## KID FIXES

**Scope and provenance.** `fix/kid-field-reports` starts at exact main `6ea8044d0d4d52b030f5cdc16a672b380dedca1c`. Three GPT-6.2 Astra agents at max reasoning wrote the Rivet implementation and tests after the cloud computer was attached; Maki coordinated, reviewed, integrated, and published. No version, updater, APK, release, PR or merge change. The env-pack merge `f307ff79` is in the parent history and its TermuxBridge, Toolchain and native Python loader blobs match the parent. The brief confirms B and D were in the field build; no installed APK hash, original persisted grant data, native load log or handset trace was supplied. [Parent CI #642](https://github.com/Kaiser0733/rivet/actions/runs/48524423809) establishes the parent build, not the installed package fingerprint.

### 1. Shared Termux ground

B did not cover a reopened unbound chat: with no cwd, the parent dispatched into Termux HOME and only afterward said “not shared.” A primary-storage alias such as `/sdcard/…` could bypass the same-folder check, a selected Termux HOME subfolder could fall into the bounded opaque-provider copy path, and a saved result could bypass the return proof. The VM also switched the visible folder after a failed SQLite save. These paths are reproduced, not a reconstruction of the kid’s handset.

The bridge now asks for a real project or explicit grant before relative/default execution; routes selected primary aliases and a verified Termux provider’s picked HOME subfolder through the direct nonce proof; and withholds stale output and “shared” receipts if proof fails. Explicit unrelated absolute paths remain Termux-only; other opaque providers retain their existing limits (32 KiB, 128 entries). Move this chat binds an existing folder, without copying files, moving session rows or merging projects. A failed save retains the previous binding. Permission and setup failures remain explicit. Independent Kotlin/Bash checks: routing 1/5 → 5/5, return proof 1/2 → 2/2; ten two-way writes passed on the fixed fixture.

### 2. Sandbox Python

D could report a native loader failure but its process-wide permit stayed consumed after a failed/killed load, so later commands could not check again until Rivet restarted. It did not create memory for the first import. In addition, even ASCII DNS imported the packaged Unicode tables through IDNA. Fresh commands and interactive shell owners now get isolated permits, still fail closed within their own lifetime, and never auto-replay a command. The stock codec now loads Unicode only when Nameprep needs it. The native binary, memory caps and TLS verification are unchanged. The loader keeps the real module/cause and an actionable retry message.

The stock ARM64 Rivet CPython 3.12.3 ran under Google AOSP API 28 Bionic using QEMU user-mode. Synthetic low address-space headroom reproduced “couldn't reserve 1175552 bytes” on the parent. At +512 KiB and +1 MiB, the same ASCII IDNA operation failed on parent and passed with the fix; both passed at +4 MiB. This is not a physical memory reading or the original handset limit. On fix, 10/10 cold full-import invocations succeeded under the existing 768 MiB virtual backstop; 3/3 local TLS controls accepted the valid fixture and rejected wrong hostname and untrusted CA. A killed loader blocked its own later child but not a separate fresh owner. Exact codec parity checked the shipped stock behavior on ten Unicode/edge and six ACE examples, including errors.

### 3. Browser renderer

The parent discarded startup OOM, confused a cap after reserves with system RAM available, treated a failed URL as a healthy reader, and could consume a pending renderer death with status or reload a hidden page immediately before teardown. The unchanged normal-page governor sets aside 300 MiB plus 150 MiB working room and any local-model footprint, and refuses a visual renderer below 60 MiB effective allowance. With no model and no tighter limit, 509 MiB available leaves 59 MiB; 510 leaves 60 MiB (reader-first may still apply). That is policy arithmetic, not device PSS.

Failures now distinguish memory refusal, known allocation failure, provider failure and renderer death. Status separates system availability, Rivet process PSS and estimated browser pressure; unmeasured renderer PSS stays unknown. No auto-reload before memory teardown or replay of a side effect. Preserve the chat/run and target URL, then inspect the fresh page/server state before retrying. A system kill does not prove OOM, and the fix cannot resurrect unsaved form state or rule out a submission reaching the server.

### Verification

Code commit: [`737b2986`](https://github.com/Kaiser0733/rivet/commit/737b298600e897948719492ccdccc94e493a8aa0); exact tested code tree `095e25dd797a6b06c279e63a49ff8ee7d7f6f39a`. All 30 uploaded code/test blob SHAs and the final GitHub tree matched the tested checkout. This report is a report-only follow-up.

`gradle :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest --offline`, Gradle 8.13, Temurin JDK 21, SDK 35 and verified Robolectric images: **2,407/2,407 app tests (392 XML suites)** and **2/2 terminal tests**, zero failures, errors or skips. The terminal test result was up-to-date on the successful full rerun. Exit 0, BUILD SUCCESSFUL in 5m21s. The earlier full invocation was not clean: 20 unrelated updater cases lacked offline API 26/29 images. Both artifacts were checksum/ZIP verified before the clean rerun. An earlier scope run caught a 6-token estimate increase; tool copy was shortened back to its exact prior byte length. The unchanged coordinator estimates and the hard budget tests passed.

| Android focused fixtures (same test bytes) | Parent passes / run | Parent behavioral failures |
|---|---:|---:|
| Shared Termux bridge | 16 / 24 | 8 |
| Chat move persistence | 0 / 1 | 1 |
| Python command isolation and install-over | 0 / 2 | 2 |
| Browser startup, budget, death, recovery | 4 / 15 | 11 |
| **Total** | **20 / 42** | **22** |

Parent failures above were behavioral assertions, not configuration/compilation errors. No skipped cases. The Python-specific suite also reproduced 2/2 expected red assertions under CPython; the fixed shared-extension CPython scripts suite ran **129/129**, no skips. The default host variant ran 129 with 126 passes and 3 expected shared-extension skips; these are alternate invocations, not additive.

**Fixed comparison: 42/42** of those same Android cases passed in the final app suite (Termux 24/24, saved folder 1/1, Python 2/2, browser 15/15). This includes the exact tests named `TermuxSharedProjectTest`, `ChatViewModelTest.aFailedMoveKeepsTheOldChatFolder`, `PythonCommandIsolationTest`, and the three `KidRenderer*` classes. The scope runs and the final suite overlap; do not add them together.

### Required device check before release

1. Install over the same signed app; do not clear or uninstall it. Reopen the existing kid chat. If unbound, choose **Projects → Move this chat** and pick the folder already holding the files. Use the file tool to write a disposable numbered marker, read it in Termux under returned `$RIVET_WORKSPACE`, write it back there and read the next turn under `file_tool_root`. Repeat #2 and #10 across restart/reopen. Check permission denials on a disposable folder, no new session/copy, and no loss of existing data.
2. In that same large session, use sandbox Python, not Termux: try plain arithmetic, `import unicodedata, json, sqlite3, ssl`, Unicode normalization and a normal certificate-verified HTTPS request. Repeat ten fresh commands and a stop → fresh command; preserve the first loader message if it fails. No guard changes or credentials in logs.
3. Run browser status before/open/close in that session; collect scoped main/process memory, current cap, and separate renderer PSS only if the WebView process is identified. A fast actionable refusal is acceptable when the phone cannot start the renderer. Free memory and explicitly reopen; exercise actual renderer death on a harmless page, not a live Kaggle submission. Verify no work is silently replayed. Original physical-phone results, OEM Termux grants, install-over, real renderer PSS and live Kaggle recovery remain unverified here.

## KID FIXES ROUND 2

Base: `f078edce01393802ad785a14235503f3844b8bd5`. Tested code tree: `d9b8dce267e614bdc845bcfece438dbfa2957dfb`. GPT-6.2 Astra subagents at max reasoning wrote the changes and tests on the cloud computer; an Astra reviewer checked the integrated patch. Maki coordinated, ran the combined Gradle verification, and published the report.

### Shared Termux folder identity and locking

Commit `8dde0f5d0eff5d37acd97b121e065ba954807fc3`. Files: `TermuxWorkspace.kt`, `TermuxBridge.kt`, `TermuxCommand.kt`, `AgentToolError.kt`, `LocalTreeForTermux.kt`, `TermuxSharedProjectTest.kt`.

The Termux picker supplied a private lexical document path for the standard `~/storage/shared` shortcut, although the actual folder was under Android primary storage. The bridge compared the lexical root to the device-storage path and therefore missed both the shared receipt for `/sdcard/…` and the overlapping workspace lock. Casting the path to `canonicalFile` in Rivet would still depend on Rivet being able to traverse Termux's private directory, which it cannot reliably do across the Android UID boundary.

Project only Termux's standard `storage/shared` shortcut to Android's actual primary-storage root. Use that identity both for cwd aliases and for overlapping workspace URI locks, including persisted grants when no active project is supplied. In the Termux shell, before executing the user command, verify the picked folder, the supplied cwd if it differs, and the dispatch cwd physically match the expected directory; keep the verified cwd and still require the SAF nonce. A moved shortcut or unrecognized symlink that disagrees with the expected root is refused without a shared receipt. Real private HOME subfolders still work; whole HOME is still not a shared project.

### Safe standalone Termux cwd after project loss

Commit `07b7ef8865a308d31fa51d5175026ef18c7a8a4a`. Files: `TurnRunContext.kt`, `TermuxBridge.kt`, `TermuxPrivateCwd.kt`, `TermuxSharedProjectTest.kt`.

The old turn remembered only that a project once existed, so all absolute paths were rejected together. Keep the original tree ID as a deny witness, not a grant. A deliberately named absolute private Termux directory can run under the original dangerous-action approval only after the Termux shell proves it is physically inside Termux's private data and neither equal to, above, nor below the old physical project. Compare both the projected and picked paths for a Termux shortcut. The command stays Termux-only with no workspace variables, grant recovery, shared receipt or nonce. Unresolved, missing, opaque, retargeted-to-that-directory, overlapping, or non-private paths still fail closed. A real command exiting 125 is not mislabeled as a guard refusal.

### JiT tests and suite results

The same two test source blobs were used on exact `f078edce` and the final code tree: `e7cb641b97d46cc145c8ad89e989976389136cda` (tests), `8ab4ac904a8099a8a9c8fe4a28c41662ea56372a` (provider fixture). Only those two files were overlaid on the parent; its production files were unmodified.

| JiT method | Exact parent failure | Fixed |
|---|---|---|
| `aTermuxStorageShortcutAndAndroidCwdAliasesUseTheSameSharedFolder` | `/sdcard` returned a Termux-only receipt with no shared workspace proof | PASS, including the alternate Android path spellings |
| `aTermuxShortcutGrantCannotWriteDuringADeviceStorageSandboxCommand` | Termux ran the competing writer instead of returning `termux_workspace_busy` | PASS; no dispatch while the real sandbox lease is held, then successful retry and readback |
| `aRetargetedTermuxStorageShortcutCannotRunTheUserCommand` | The command ran and returned a shared receipt after retargeting | PASS; refused, no payload or shared receipt |
| `anUnrecognizedTermuxSymlinkRootCannotRunTheUserCommand` | The command ran through an unsupported private symlink | PASS; refused before payload |
| `lostProjectAllowsExplicitPrivateHomeWithoutRestoringItsGrant` | `workspace_unavailable` instead of exit 0 | PASS; private-only, no grant restored |
| `lostPrivateProjectAllowsADisjointPrivateSiblingAndPreservesItsOwnExitCode` | `workspace_unavailable` instead of the command's actual exit 125 | PASS; stdout and exit preserved |

- Focused Gradle `TermuxSharedProjectTest`: **27/33 on the exact parent, with the six expected assertion failures, then 33/33 on the fix**. Other controls cover parent/child/project aliases, revoked grants, physically retargeted shortcuts and malformed/opaque paths. Neither run skipped any focused case.
- Full fixed Gradle tasks `:app:testDebugUnitTest` and `:terminal-emulator:testDebugUnitTest`, offline with Gradle 8.13, Temurin 21, Android SDK 35/NDK r27c and verified Robolectric dependencies: **2,416/2,416 app tests (392 test XML suites), 2/2 terminal, zero failures, errors or skips**. Exit 0, 5m22s.
- Supplemental actual Kotlin/Bash host checks for root/nonce/write routing: **1/5 parent → 5/5 fixed**; separate fixed private-cwd shell checks: **11/11**. The default Python suite ran **129: 126 passed, 3 expected environment skips**; Python was not changed or rebuilt for this round.

### Gaps and scope

No handset test, signed install-over, or OEM-specific Termux/SAF test was run. On the handset, bind a disposable existing folder through both pickers; check a round trip using `/sdcard/…`, hold a benign sandbox writer and check that the competing Termux writer is refused until release, then retry. Also revoke a disposable project's grant without removing its folder and confirm that explicit disjoint private HOME still works without a shared receipt, while the old folder and its aliases remain blocked.

The lock covers managed in-app commands while the lease is held. It does not serialize independent Termux sessions, detached processes, or a Termux command still live after an unconfirmed timeout or cancellation. No PR, merge, APK, version, updater, schema, manifest, or unrelated product change.

## KID FIXES ROUND 3

Exact re-audit base: `97395664c81e4935ce1a21cb112b59c659360e56`. Code and tests: `17241d3f7233f83db6546b851641a8eb9a6d6817`. Tested code tree: `59a345c2b0e446dc2d66c6e3834b277952bae088`. GPT-6.2 Astra subagents at max reasoning wrote production code and tests on the cloud computer; a separate Astra worker reviewed the integrated diff. Maki coordinated, ran the Gradle verification and published.

### Root cause and fix

Round 2 covered the standard `storage/shared` shortcut and tested unknown symlinks with an omitted cwd. An explicit absolute cwd that missed the lexical root check still went directly to the Termux-only branch. That skipped the physical shell check and the workspace lock. The fallback was wrong in either picker direction; an existing alias binding could also hide a live sandbox writer from an otherwise recognized device-storage route.

There is no unchecked absolute-cwd fallback now. A shared route maps to one workspace identity and takes the workspace locks before dispatch. Termux rechecks the picked folder and the supplied alias where applicable, enters the verified physical cwd and proves the SAF nonce before the user command. Standard `~/storage/downloads/<folder>` projects to `Download/<folder>` on Android primary storage, alongside the existing `storage/shared` mapping. Shared calls conservatively include relevant persisted Termux tree locks even when the picker’s private path cannot be proved different from the device-storage path by Rivet’s UID.

An unmatched absolute cwd can run as Termux-only only after the same Termux shell can prove it is physically disjoint from the selected and relevant persisted local roots. Check both the projected and picked paths and both directions of ancestry, with bounded inode comparisons. An ambiguous or inaccessible witness refuses before the payload and never returns a success receipt. An unresolved or retargeted shortcut can be rebound to its real folder rather than dispatched on a guess. Lost-project handling still requires a proven private cwd and does not restore a grant.

Changed files: `TermuxBridge.kt`, `TermuxWorkspace.kt`, `TermuxCommand.kt`, `TermuxPrivateCwd.kt`, `AgentToolError.kt`, `TermuxSharedProjectTest.kt`.

### Common-sense walk

| Agent request | What the agent should see |
|---|---|
| Bound `storage/shared`: no cwd, an ordinary relative path, `/sdcard` or `/storage/self/primary` | Same verified workspace and nonce-backed receipt. The existing routes still work. |
| Bound `storage/downloads/<folder>`: explicit `/sdcard/Download/<folder>`, alternate public alias, or physical cwd | Same shared receipt and file-tool root; a write is visible through the file tool. |
| Device-storage binding plus a known Termux Downloads shortcut (both owner path spellings) | Same physically checked workspace, not a private command. |
| Unknown HOME symlink, a retargeted Downloads link, or an unresolved custom alias in the reverse direction | `termux_workspace_alias_mismatch`, actionable guidance, no payload and no shared or Termux-only receipt. |
| Either picker holds the same folder’s sandbox writer (including a custom Termux picker binding) | `termux_workspace_busy` when the overlapping route is known; no competing write or workspace proof. Retrying after the writer ends uses the same files. An unverified route refuses instead of trying the write. |
| No active project but a retained local alias covers that explicit cwd | The same overlap protection applies; no quiet fallback. |
| Proven unrelated absolute cwd, or independently verified private cwd after project loss | Explicit Termux-only result without a shared receipt or restored grant. |

**Never:** run a shared starting cwd without the project lock, label it Termux-only, run a payload before an alias mismatch is resolved, or infer permission from a saved path.

### JiT results on both exact trees

Only the final `TermuxSharedProjectTest.kt` blob `51d9c6abae33a3d080838f1a46fc89b5a4c20934` was overlaid onto the old code; the same bytes were run on the fix. These are real Gradle/Robolectric tool tests with the actual bridge, sandbox lease and host Bash, not just string matching.

| JiT case | Exact parent failure | Fix |
|---|---|---|
| `downloadsShortcutWithExplicitStorageCwdsSharesFilesAndProof` | Returned Termux-only with no shared proof | Pass |
| `downloadsShortcutCwdCannotWriteDuringDeviceStorageSandboxCommand` | Ran a competing write instead of returning busy | Pass |
| `deviceStorageBindingSharesAKnownTermuxDownloadAliasWithTheSameLock` | Reverse Downloads route ran the competing write as Termux-only | Pass |
| `retargetedDownloadsShortcutWithExplicitCwdStopsBeforePayload` | Ran the payload after the shortcut had moved | Pass |
| `unknownTermuxPickerSymlinkRefusesExplicitPublicAndPhysicalCwds` | Ran through the public path under an unknown picker alias | Pass |
| `deviceStorageProjectRefusesACustomTermuxAliasToTheSameFolder` | Reverse custom alias ran the payload as Termux-only | Pass |
| `noActiveProjectDoesNotBypassAStoredTermuxAlias` | Stored alias was ignored and the payload ran | Pass |
| `deviceStorageCwdCannotWriteDuringSandboxCommandOnItsTermuxAlias` | Returned a shared result but ran the concurrent write without the overlapping alias lock | Pass |

- Focused Gradle class: **34/42 on the exact parent, eight expected behavioral failures; 42/42 on the fix**, zero errors or skips either way. All 33 previous tests and the new legitimate-disjoint-cwd control passed on both.
- Full fixed Gradle: **2,425/2,425 app tests (392 XML suites), 2/2 terminal**; zero failures, errors or skips. Normal Gradle worker, Gradle 8.13/Temurin 21/SDK 35/NDK r27c, offline after dependency setup. `:app:testDebugUnitTest :terminal-emulator:testDebugUnitTest`; exit 0, 5m57s.
- Supplementary exact-source Kotlin/Bash checks: **1/7 parent → 7/7 fixed**. Default Python host suite on the fixed tree: **129 run, 126 passed, 3 expected environment skips**; Python was unchanged.

### Limits and handset check

Host fixtures do not verify the actual Termux UID/mount namespace, Android/OEM SAF or a signed install-over. On a handset, bind a disposable Downloads subfolder through both pickers, use explicit public and private-alias cwd, verify a shared receipt and a round trip, then repeat while a sandbox write is holding the folder. Retry only after it releases. Check unknown or retargeted aliases refuse without any marker file. Android’s standard primary aliases remain the supported device-storage projection; exotic mount spellings or unidentified provider aliases are not a verified guarantee.

This is a starting-directory and managed-command guarantee, not a sandbox for a script that intentionally changes directory, a manual Termux session, or a child still running after unconfirmed timeout/cancellation. A missing or unidentifiable relevant root can now conservatively refuse a standalone explicit cwd. No version, schema, updater, merge, PR, release or APK changes.

## RIVET 3.0 · BATCH A

**Branch:** `fix/rivet-3-batch-a`. **Parent:** `f33690189d7c19269a84de97689f42f70e6f8ec0`, verified against upstream main and v2.2.0 before building. The changes are authored as Kaiser0733. GPT-6.2 Astra max wrote the code and tests; Maki coordinated the evidence and branch. Kaiser and Misty supplied the product brief.

**Evaluated source:** `3a9a61b095e86ea7b624542bb294cecbe8558668`. App production code is unchanged from `607f29a148b6f07cd2dd335b8698f428499fa492`. The report-only commit does not change app code or test fixtures.

### What changed

- **Action ownership and recovery.** A native run claims one conversation. Pending reviews are one-use, owner-scoped and expire with monotonic elapsed time. Checkpoints and durable start markers don't grant permission. Withdraw access or press Stop before dispatch and nothing is sent. If the effect could already have happened, keep that receipt and never blindly repeat it under a different call ID. Worker and projectless receipts are private and scoped. Resume reopens the exact app-owned receipt and matches its owner. Missing, malformed, legacy or wrong-owner proof allows inspection, not new effects. Imported project receipts cannot replace an app-owned one; a durable typed unknown result also prevents repeating the same operation under a fresh call ID.
- **Actual handoff checks.** Browser interactions, upload chooser, native file chooser/capture and terminal launch recheck before their late Android effects. A human picker keeps control. An offered file isn't proof the site received it. Keep existing Termux physical identity checks, Undo, permissions and updater; no new local shell sandbox.
- **Data and route.** App observations/project evidence use native provenance even when an adapter needs a User transport frame. Additional folder registration, actual Android grants and the captured model/account cannot be swapped under a live or resumed request. Track prior data scope locally to avoid sending old bound history after a scope change. Chat-only sends neither the old bound replies nor private summary/archive, and it only exposes the exact shared attachments. A fresh limited turn after lost project access keeps the standalone phone/Termux path with no old project context. Manual compaction rechecks a previously pinned scope or adopts only compatible legacy history; current or recorded extra-folder history cannot be silently re-granted. Selecting a different folder changes the next model view, not the still-running turn’s captured grant. The original chat remains visible.
- **Lean prompt and real choice.** Required app contracts stay; workflow and repetition advice are optional and tied to the actual route. Defaults, Blank and Custom are distinct from missing settings. Existing accepted tasks keep their prompt/route. The compact local branch preserves an allowed custom prompt once and refuses an oversized one before generation. Presenting requested files stays in the relevant tool contract. Historic auto-title cannot reopen to a different provider; no additional model helper was added.

### Commits and important files

- `40e0935`, `770c75e`, `7715615`: `ActionAuthority.kt`, `AgentLoop.kt`, `AgentApprovalGate.kt` and `RunJournal.kt`; keep owner claims, one-use review, durable dispatch receipts and a safe resume when proof is lost.
- `351ab22`, `5d398d7`: final `RuntimeController`, `TermuxBridge`, WebView chooser, Android intent and capture boundaries. Keep real recipient/file checks and the existing launch, capture and checkpoint contracts.
- `79534db`, `f267105`, `459ebfe`, `8cec747`: attributed `InternalContext`, `CodingSessions`, native folder incarnation, scoped HTTP evidence and exact WorkerRunner prefix checks.
- `b18d637`, `83ff335`, `8a3be02`, `725f0aa`: `PromptComposition`, `LocalPrompt`, `ProviderRuntimeSource`, `ChatViewModel`, `WorkerRunner` and `UserPromptSettings`; lean prompt, exact recipient, explicit composer scope, saved preference and compatibility controls.
- `98a8b7d`, `abcaf3e`, `607f29a`: fence auto-title in `ChatViewModel` and measure the actual browser chooser, preference UI and manual low-RAM fixture without nondeterministic starting state. No production renderer-governor changes in these final commits. `3a9a61b` only synchronizes the two-worker spend test recorder; the exact totals and real worker overlap are still asserted.

### Parent witness ledger

| Witness | Observed on the exact parent |
| --- | --- |
| J01 session claim | Competing owner replaced live owner. |
| J02 native expiry | The five-minute-old card was accepted. |
| J03 normal write after receipt wait | First run reached the fake write after the grant was withdrawn. |
| J04 projectless journal | The turn didn't return the required durable-journal refusal. Parent assertion stops there; the secondary native launch-count assertion was not reached. |
| J05 worker after loss/reopen | Same fake effect ran twice (expected one), despite a new call ID for the retry. |
| J06 memory flush | Old approved memory wrote despite withdrawing the grant during receipt persistence. |
| J07 legacy copy | Newer editable project mirror replaced a private unresolved receipt. |
| J08 agent upload | The revoked agent upload reached the chooser with one offered file. |
| J09 phone capture | Native capture was allowed, then project save was reached after revocation (one write instead of zero). |
| J10 activity projection | Pre-dispatch cancellation, interrupted action and unknown outcome weren't distinguished. |
| J11 provenance | Project/goal/worker/clock/archive data appeared as extra human topics. Native adapter roles and benign denied sink controls held. |
| J12 chat-only attachment | The fake provider got text from an earlier project reply. |
| J13 lean default | The common prompt repeated the model/workflow instead of a small structural core. |
| J14 prompt settings | No saved Blank/Custom control. |
| J15 compact custom | The compact Local system text dropped the explicitly supplied text. |
| Added route check | A queued same-ID/model turn sent to the replacement base URL. |
| Added Termux main-hop and secondary-grant checks | Each matching fake launch after withdrawal went through once when it should have been withheld; unchanged safe grant control sent once. |
| Added sandbox service wait | Revoked fake native launch ran once when it should have been withheld; current-grant control ran once. |
| Added native grant to HTTP | Real local fixture HTTP recorded one post-withdrawal arrival vs the required zero. Same unchanged grant reached the same loopback sink successfully. |
| Added asynchronous title handoff | A new chat's background title reached the local HTTP sink once after permission was withdrawn. The actual main reply still completed; the identical retained-grant title sent once. |
| J16 worker retry + reopen | The second request rewrote system text despite an unchanged authorized route. In the paired worker test the candidate kept the actual hosted wire and definition order through the third request and reopen after one harmless read. |
| Added restored route | Selecting an unavailable saved model silently selected an unrelated active route. A deliberate later selection and the ordinary new-chat choice remain distinct. |
| Added missing action proof | A prior typed unknown native outcome, with no in-memory journal, let a regenerated proposal reach a fake sink once instead of zero. The worker variants also exercise a deleted or malformed app-private file. |
| Added repeated Termux timeout | Older behavior sent the same command three times without a result, compared with one start on the candidate and an honest unknown receipt. Three *distinct* commands still use the existing latch. |

**Parent totals:** 49 distinct valid tests, 25 intended behavioural failures and 24 passing controls, zero skips. The rerun of the same capture test, the ineligible-title setup timeouts, and independent repeats of J16 or the renderer control are not counted twice. All external-looking URLs, accounts, writes and callbacks in this evidence are local fakes.

### Candidate verification

| Suite on the final source | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| Android app JVM, Robolectric and Compose | 2,466/2,466 | 0 | 0 |
| Terminal emulator JVM | 2/2 | 0 | 0 |
| Python, including the shared-extension tests | 129/129 | 0 | 0 |

All **25** intended parent failures pass on the final snapshot, and all **24** parent controls still pass. These 49 matched cases are included in the app total, not added to it. The checks include same-chat ownership, stop and grant changes at actual fake native handoffs, known versus unknown recovery, true chooser preparation with zero re-offers, held termux and sandbox launches, and exact scope at main and title HTTP handoff. The retained-grant controls each verify the expected local send. Deleted and malformed private worker-journal fixtures hold replay and new effects. The worker retry/reopen test compares the same prior hosted request bytes and tool order before and after live observations change. Its test client is a fixture, not a real provider.

The full run also preserved earlier scrolling/transcript, Undo/checkpoint, goal rounds, composer queue, provider-route choice and renderer-pressure controls. Default/Blank/Custom and save/cancel/reopen exercised the native settings screen with an isolated initial preference. Mocked receiver/output checks prove the tested boundaries, not actual handset timing, Android app installation, provider billing, or global device isolation.

The first broad `459ebfe` run was not clean: 2,411/2,456 app tests passed. The next full `8cec747` run was 2,461/2,464. The three remaining failures were not hidden: an upload fixture had replaced the real dispatcher's single-attempt classification with read-only; a renderer test intermittently observed Normal after requesting a strict-diet refresh; and the prompt-settings test relied on an unseeded preference. The final fixtures exercise the real chooser preparation and zero-offer sink, preserve the renderer threshold/reload/loopback assertions and isolate only the preference/setup. The title send fence is an independent change, not a fixture adjustment. `607f29a` cleared all those and all 49 paired cases; the one full-suite failure (2,465/2,466) was an unsynchronized summation in the concurrent-worker test’s fake recorder, which reported 200 instead of 320. The fixture now counts both receipts and insists on the original 320 input / 120 output total. The product spend recorder already serializes account updates on the Android main dispatcher.

### Common-sense walk and what remains

1. Two taps must not claim one conversation twice. A pending card follows its owning chat; opening another chat does not let it approve the first. Deny or Stop before send and the fixture records zero writes/launches; Stop after handoff shows an unknown result instead of pretending it never ran. Reopen, look at the receipt and check the effect before asking for a new action.
2. Keep a project open and ask about a shared file with Chat only. It can read that attachment and cannot reopen the project's files or send an earlier project reply. Switch provider while a message waits and the old accepted message can't jump to the new endpoint. A deliberate, later user send has its own scope.
3. Set Blank, reopen, cancel another draft and verify Blank stays. Choose a short Custom or Defaults, apply to an idle chat and verify no duplicate prompt, no loss of transcript/Undo, and no hidden user message. If an old private data scope cannot be verified, original history remains visible; the app asks for a new chat before using changed grants. A damaged or missing action receipt cannot be upgraded by reopening; inspect the previous outcome before explicitly starting new work.
4. The safety mechanism doesn't make arbitrary shell code safe, retroactively attribute every byte of pre-3.0 history, recall data already sent, or guarantee a remote action happened exactly once. Known lost, changed or ambiguous scope is held; older pre-attribution records cannot prove the provenance of every byte. The migration honors positively known current bindings and does not restore missing extra-folder authority. Optional local/backend/worker transport details remain listed in the verification table.

### Token and release gates that remain

The two `CoordinatorBudgetTest` empty-project fixtures still offer 53 tools. The `459ebfe` estimator reported 7,243 and 7,250 tokens against the existing 7,872 and 7,886 fixture ceilings on a 16,000-token nominal window. This is a synthetic empty-request size check, not provider tokenization, cache, billing or task quality.

- Same-signer install-over, preservation of the real phone's Undo/history/settings, long-chat frame/memory checks, and measured low-RAM performance on Kaiser's confirmed 3.0 floor handset. The Browser-floor phone is not automatically the whole-app floor.
- Exact live deployment, cost, quality and unchanged prefix through real paid traffic for Astra 6.2 Max, River DeepSeek V4.1 Flash 1017 and on-device Llama 3.2 1B. These test-only receipts do not show provider billing, guarantee a cache hit, certify actual tokenizer/weights/system transport, or prove token/cache no-rise. No paid route or spend cap was approved here, so none was used.
- Future accepted drop: one properly signed install-over APK and a short disposable phone-only walkthrough. First confirm that the approved version, package and signer can install over Kaiser's build without clearing data. Use Chat only on an attachment, select and reopen Blank/Custom, do one test project edit, deny another action, Stop/check outcome and read/copy a redacted receipt. No PC, ADB, USB, key, download of model, screenshot or real project action. No signing/install steps here.

No APK, release, version/updater change, PR or merge was made here.

# Rivet 2.2.0 environment pack audit

- **Examined:** `7419d0c126db6c7f8cfa162a1e851f143a6e1c4f` on `fix/env-bridge-browser`.
- **Comparison:** `0bc4de7bf04f4b55f842c062e36febfacdaaba0a` (2.1.3 / 42).
- **Standard:** the main environment brief (A–E) and both addenda (F–I, J). The implementation report is evidence to check, not the acceptance standard.
- **Method:** six GPT-6.2 Astra subagents at max reasoning independently ran suites or audited assigned behavior, with the cloud computer attached before delegation. The coordinator assembled their findings. Canonical suite counts exclude focused runs and audit-only probes. Parent overlays supplied tests or harness fixtures only; no implementation changes were made to either audited tree.

**Decision: NOT CLEAN.** Do not treat a green focused regression as proof of the entire behavior bar. Fix or explicitly narrow the behavior called out below before release, and run the device gates separately. This branch adds this report only. No PR or merge.

## Scope

The pinned diff has 33 commits (32 implementation/test/metadata commits plus the report-only head), no merge commits and 105 changed files. The implementation report's 32 commit subjects, hashes and file lists matched the commit trees. `git diff --check` was clean. The app stays at 2.1.3 / 42; no self-updater, APK/release, companion or unrelated refactor was found. Seven paths overlap the independent vanish/lag branch, but the overlapping hunks here implement browser/metadata/runtime/goal changes or their tests, not transcript paging or streaming layout changes. Git can verify the history and file contents, not the earlier author's model, reasoning setting, computer attachment or publication tool.

## Device gates, not marked as passed

- **A/B:** installed Termux and actual Android UIDs, write/read handoff, permission revocation, and storage-provider/device differences. No Kaggle command ran on a phone.
- **C/E:** real WebView callback ordering, memory pressure and renderer restart, PixelCopy/PSS, and a real long-running page. Bitmap dimensions in the JVM fixture do not establish a reduction in process RAM.
- **D/F:** Android's production Python loader and real HTTPS/TLS under memory pressure; live model usage, account-specific prices, and actual billed totals. Linux shared-extension experiments establish a mechanism, not the phone's original cause.
- **I/J:** actual default Android browser resolution and local-preview reachability; native chooser argument propagation, URI read lifetime, control handover and confirmation by a real upload page. No Kaggle account/site acceptance was used.

## Fresh full suites

Clean, detached checkouts; Gradle 8.13, JDK 21, Android SDK 35 and Robolectric. Android counts are raw JUnit testcases, not class or task counts.

| Command / fixture | Head: run / passed / failed / skipped | Parent: run / passed / failed / skipped |
|---|---:|---:|
| `:app:testDebugUnitTest` | **2,300 / 2,300 / 0 / 0** | **2,191 / 2,191 / 0 / 0** |
| `:terminal-emulator:testDebugUnitTest` | **2 / 2 / 0 / 0** | **2 / 2 / 0 / 0** |
| `python3 -m unittest discover -s scripts -p 'test_*.py'`, CPython 3.12.16 | **115 / 114 / 0 / 1** | **106 / 106 / 0 / 0** |
| Same full Python discovery with shared-extension CPython 3.12.10 | **115 / 115 / 0 / 0** | **106 / 106 / 0 / 0** |
| Linux native command-owner-death check | **1 / 1 / 0 / 0** | **1 / 1 / 0 / 0** |

Head app: 373 XML suites and 2,300 unique test IDs. Parent app: 355 XML suites. Both completed clean. The standard head Python skip was `test_native_objects_work_without_the_data_zone_symlinks`: that host interpreter did not have both shared extensions; the second full invocation exercised it successfully. Do not add the two Python runs together.

The head's initial Gradle attempt executed terminal 2/2 but the cloud executor restarted during app-test compilation; it produced no app count. The completed retry is the head count shown above. The historical five-second provider sign-in failure was **not reproduced** in this audit: the exact test passed in both full runs (head 0.035 s, parent 0.127 s) and in the isolated fresh parent run. We verified the historical head failure from raw XML; we do **not** certify a pre-existing parent failure from the fresh evidence or infer a root cause.

## A–J behavior verdicts

### A

**CLEAN (host).** The bridge treats `Activity.RESULT_OK` (−1) as [Termux transport success](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent#run_command-intent-result-extras) and separately interprets shell exit. Real Bash plus simulated Android result broadcasts exercised warnings, both output streams and lockout. Four warning-producing successful commands dispatch; 3 actual nonzero/transport failures stop the next dispatch. Exit 7 produces the specific failure code with both streams. The no-broadcast control already passed on parent. Installed Termux and real Kaggle CLI remain device checks.

### B

**NOT CLEAN.** The bridge checks the explicitly granted folder before dispatch, labels the path and `RIVET_WORKSPACE`, and returns a failure rather than silently falling back to HOME when the check fails. The tested same-folder case works. But the next sandbox read can silently return stale data: an exact-head AgentToolExecutor/JVM/Bash probe wrote a same-length file via a registered nested shared grant, kept its timestamp, and got exit 0 and the advertised shared path. SAF read the new bytes; the next sandbox command read the old bytes and reported `sync:no_changes`. The bridge invalidates the selected grant URI but the project mirror is cached under its parent URI (TermuxBridge.kt:80–89,116–139; RuntimeController.kt:181–189; WorkspaceMirror.kt:119–133,727–755). The report’s general same-size/same-mtime next-call claim is false. The report correctly discloses that opaque/cloud grants get no automatic fallback; the brief asks for an automatic sync where direct sharing is impossible, so that is a product gap, not a verified pass. The guidance and shell export name `RIVET_WORKSPACE`; the successful tool result names `workspace_path` and `file_tool_root`, not the variable. That is a second report wording error (TermuxBridge.kt:275–280,315–319).

### C

**NOT CLEAN.** Fresh focused JVM runs verified route choice, bounded/cancelled waits on the tested paths, ordinary renderer death and recovery, bitmap geometry, common raw routes and the 250 MB / 2 GB controls (2 GB default, loopback exempt). A local 24-byte response arriving at one byte/sec completed on parent at 23,019 ms, but head returned `browser_timeout` at 20,013 ms, confirming a whole-body bound rather than simply a per-read limit. These checks do not establish that *every* wait or raw source works. Three additional exact-head checks failed: (1) after a successful reader open, an interactive action at 490 MiB available RAM returned `browser_renderer_blocked` but the card remained **Done**, not **Stopped**; (2) a whitespace-only `text/plain` body produced no text and zero chunks; (3) an explicit reader open of `text/xml` returned readable text “Job” and `needs_renderer:true`, not the XML source. The first refusal is thrown before setting card state (BrowserSession.kt:2942–2945; BrowserTools.kt:82–95; LiveBrowserCard.kt:47–51,81–83). The raw paths drop blank content or send XML to readability (ReaderExtractor.kt:78–81; BrowserSession.kt:791–795; ReaderService.kt:88–100). These disprove the report’s general stopped-card/raw preservation wording; the normally tested death/raw cases still pass.

### D

**NOT CLEAN.** With writable session state, the native loader uses the installed libraries, detects failure and refuses a second load in that run. On Linux CPython with the real shared extensions, the five same tests ran 1 pass/4 fail on the exact parent and 5 pass/0 fail on head, with no skips; both field messages were reproduced on parent. No retry loop was found. Local Linux TLS checks on both pins rejected an untrusted certificate, accepted a trusted fixture certificate with the correct hostname and rejected it with a mismatched hostname. On exact head with the session-status directory unwritable, the clear first import failure also reported that it could not record the failure. After restoring the extension, the next Python child in the same run succeeded. The cross-child latch is best effort (`_rivet_native.py:16–22,34–43`), so the report’s unconditional “stays failed for the rest of that Rivet run” is wrong. This is a host fixture, not a reproduction of the phone’s original memory behavior.

### E

**NOT CLEAN.** Regular open calls reuse a tab, malformed string flags are rejected, and URL/DOM waits are bounded with a 30-second default and 120-second cap. The existing omitted and true/false tab controls were already green on parent. The report names the flag `new_tab`; the actual argument is `new_window` (BrowserTools.kt:109–112,639–652). Also, the exact head’s generated selector script only checks the first DOM match. In an independent deterministic DOM replay, when a hidden match preceded a visible match, “present” did not match and “gone” did match; both controls with one visible or hidden element behaved normally (BrowserSession.kt:1242–1263; BrowserTools.kt:681–689). This is an ordinary selector behavior mismatch, not a hardware finding.

### F

**NOT CLEAN.** The exact River DeepSeek-V4.1-Flash-1017 route gets the [listed context](https://docs.river.ai/guides/inference-models/) and [USD rates](https://river.ai/), with 272,000 tokens about 26% of the window; unrelated gateways do not inherit River rates. Unknown/unpriced calls normally hide a partial subtotal, but paid **compaction summary calls are not entered in the ledger**. Exact-head test-provider probe: one summary plus one main call each reported 10,000 cold input and 1,000 output tokens; the footer showed about **$0.0017**, not the two-call **$0.00336** (ContextPreparation.kt:348–367; ChatViewModel.kt:3034–3042,3212–3226). The broader catalog bar also fails: River GLM-5.3 is a shipped identifier with a [published context and USD rate](https://river.ai/), but exact lookup returns neither for that route; the generator registers only two River DeepSeek IDs (generate_model_prices.py:87–90). [Published-free Z.ai models](https://docs.z.ai/guides/overview/pricing) are treated as unpriced because the generator drops all-zero rates; a paid-plus-known-free run consequently hides the paid amount. [Sarvam's INR-priced DeepSeek aliases](https://docs.sarvam.ai/api/token-factory/models/deepseek-v4.1-flash-1017) have no displayed price, a disclosed USD-only limitation rather than a wrong currency conversion. A manual per-million fallback can intentionally price an otherwise unknown model (including guessed 2× output); it is a user override, not a cross-gateway leak. The report is right about known-plus-unpriced ledger entries, but not if read as a complete run cost.

### G

**CLEAN (host and Compose).** A model pause shows the reason in the goal bar and the existing detail action displays the full text. User pauses are distinct; ending or clearing removes the old reason, and round scheduling is unchanged. Actorless legacy records show a neutral label unless the old progress explicitly records “Paused by user.” The 29-case group covered Compose and in-memory serialization. The report places a cold-store test in that group, but the actual store-reopen check was a separate three-case ChatViewModel group: `modelPauseStopsGoalRounds` found null rather than a model pause actor on parent and passed on head (2 pass/1 fail → 3/3). The completion and user-stop controls already passed.

### H

**NOT CLEAN.** The examples `kaggle kernels`, `lichess elite dataset`, `kaggle.com` and complete permitted URLs work, with one classifier shared by the bar and agent. But ordinary search text containing a colon, such as `dataset: chess openings` or the common `site:kaggle.com chess openings`, still errors rather than searches. A valid bare internationalized host (`bücher.de`) becomes a search instead of navigating. Reproduced against the exact head classifier; rejected real URLs must still not be sent to search. The report’s broad “words become a Google search / bare host becomes a site” wording is incomplete.

### I

**NOT CLEAN.** The new button on browser and chat preview launches only on tap, preserves the embedded view, accepts local HTTP(S) preview URLs and handles a missing browser. However, it can open the **previous** URL after a normal single-page app updates its history. The exact-head `LiveAddressAudit.externalButtonUsesLiveSinglePageUrlAfterAHistoryOnlyNavigation` test drove the real session/client and Compose button with a stub WebView: the rendered path moved from `/dataset` to `/dataset/results` via a same-document history update; no intent fired before the tap, but the captured tap intent used the old path. BrowserScreen.kt:173,421 reads stored state; BrowserSession.kt:2734–2742 only applies history updates when it previously armed its own back/forward navigation. [Chromium’s WebView observer](https://chromium.googlesource.com/chromium/src/+/7ff01e252a409a5d0fd3b735dc476a243155a052/android_webview/java/src/org/chromium/android_webview/AwWebContentsObserver.java) sends visited-history updates for committed same-document navigation; this probe was not on a phone. The report’s “current HTTP(S) address” is therefore not generally true. Separately, the inherited `open_url` phone tool can fall back from a Custom Tab to a generic `ACTION_VIEW` without a button tap in Full YOLO (Ask/Basic require approval). That is not a call to the new button and did not drive the verdict.

### J

**CLEAN (code and simulated chooser); native handoff NOT VERIFIED.** Verified source scope, file-count/size limits, approval modes, one pending chooser, one use, accept/multiple/capture checks before offer, expiry, user takeover, changed-file rejection and no replay of a completed receipt. The tool reports an offer to the chooser, not site acceptance. Explicit Take control leaves the human picker alone. Physically tapping a file input while still in Agent mode can cancel that untagged chooser; it does not give it staged bytes (BrowserHost.kt:41–45; BrowserSession.kt:2262–2266; BrowserUploads.kt:126–139). The approved origin is the trust boundary; no trusted native frame identity is claimed. The ten-minute figure is a **new-open access lease**, not an on-disk erasure deadline after a process stops. The storage caps describe active accounting; orphan cleanup is best effort (BrowserUploadStore.kt:42–66). Resumed-call duplicate suppression uses tool name and arguments, not resolved origin or file version, so a newly intended use of identical arguments can also be suppressed. The report correctly marks native activation, chooser/MIME propagation, actual content URI consumption, and site confirmation as unverified. No upload to another party was made.

## Focused exact-parent regressions

These checks are separate from the full-suite totals. For features absent on the parent, a skipped test or inability to compile is not counted as a behavioral failure. If a theme was already passing on the parent, it is labeled a control.

| Item | Named checked-in witness | Observed on parent → head |
|---|---|---|
| A | `TermuxAgentResultTest.warningOnlySuccessesDoNotLockTheFourthCommand` | Only 3 commands dispatched instead of 4 → 4 dispatched. Same 28-case slice: 19 pass/9 fail → 28/28 pass. |
| B | `TermuxSharedOutputTest.anUnwritableSharedPathCannotRunTheCommandInTermuxHome` | Wrote to the HOME fixture after shared setup failed → did not dispatch there. Bridge/guard slice: 0 pass/6 fail → 6/6 pass. Separate pure/Bash head slice 6/6; one case overlaps. |
| C | `BrowserEngineRegressionTest.aRendererDeathWakesTheLoadAndPreservesTheStoppedCard` | Returned `browser_timeout` instead of `browser_renderer_died` → returned the renderer-death result and the fixture could start a fresh renderer. Engine 0/9 and reader 0/4 → 9/9 and 4/4. |
| D | `PythonNetworkModulesTest.test_later_call_does_not_attempt_a_second_dlopen` | Tried the import again and raised `ModuleNotFoundError: No module named '_ssl'` → refused a second load after the recorded failure. Real shared-extension CPython: 1 pass/4 fail → 5/5 pass. Preparation JVM: 9 pass/2 fail → 11/11 pass. |
| E | `BrowserWaitContractTest.exactUrlCanChangeDuringOneWaitWithoutDomOrScriptEvaluation` | Rejected URL-only wait as `invalid_arguments` → waited for and matched it. `BrowserPreviewTest.aStringFlagDoesNotOpenATab` also changed from fail to pass; ordinary omitted/Boolean flags were parent-green controls. |
| F | `CatalogContextMeterUiTest.publishedWindowIsAnnouncedWithItsExactDenominator` | No matching semantics node with the denominator → node present. Catalog/footer 0/7 and mixed ledger 0/1 → 7/7 and 1/1; Compose 0/2 → 2/2. The separate source-linked scope was 40/40 on head. |
| G | `GoalUiTest.modelBlockerIsVisibleOnTheBarAndReadableInFullWithOneTap` | No “Agent paused” semantics node → reason visible and full reason opens on tap. Four classes: 25 pass/4 fail → 29/29 pass. The separate user-pause witness lacked “Paused by you” on parent, then passed. |
| H | `BrowserUrlPolicyTest.searchAndNavigationHaveTheSameTargetsForTheAddressBarAndAgent` | “That page address is not valid” for the words case → both routes agree on search, host and full URL. Same class 3 pass/1 fail → 4/4 pass. |
| I | `BrowserHandoffTest.chatPreviewHandsOffTheDisplayedPageOnlyWhenTapped` | No one-tap node on the card → new button launches checked URL only on tap. All four checked-in cases: 0 pass/4 fail → 4/4 pass. |
| J | `BrowserUploadDispatchTest.resumedModelCallDoesNotOfferPreviouslyDeliveredFilesAgain` | 1 duplicate dispatch instead of 0 → 0 dispatches. `BrowserUploadChooserTest.humanPickerIsNotCancelledByAnOversizedAcceptList` also changed from callback declined to human URI returned. Parent 26/26 failed; most other reds are the absent upload route, not independent demonstrations of every chooser edge against a working parent uploader. Head 43/43 (17 chooser + 9 dispatch + 5 store/source + 9 existing BrowserTools + 3 budget). |

C/E's combined head run passed 36/36, including 9/9 governor controls which also passed parent. The audit added separate probes for gaps that the checked-in tests did not cover. These findings are not counted as failures of the repository's full standard suite.

## Implementation report fact-check

The per-item sections give the verified behavior, misleading/wrong generalizations and unavailable device evidence. Separately, the following report-wide claims were checked against raw outputs and Git rather than taken from prose:

- **Verified, historical (not the fresh audit):** archived XML had 373 app class files, **2,300 tests: 2,299 pass, 1 fail, 0 skipped**. The only recorded final failure was `ProviderEditorRequestsTest.signInChatGptPlanUsesEditorIdAndSkipsPersistWhenModelFetchFails` (five-second timeout). Historical terminal: **2 pass, 0 fail, 0 skipped**. Two historical parent overlays counted **41: 4 pass, 37 fail, 0 skipped** and **29: 7 pass, 22 fail, 0 skipped**, with eight overlapping class/method pairs; do not add result counts across runs. Fresh exact-pinned tests above determine the current verdict.
- **Verified, historical integration:** the archived app snapshots count **2,268: 2,258 pass, 10 fail**; **2,269: 2,268 pass, 1 fail**; and the final 2,300-case run above, with no skips in any. Initial raw failures included the modal wait, missing Android frame/looper, four Termux fixture assertions, three coordinator budget assertions and the provider test. The corrective commits affect those areas; the budget cap itself remains 8,000.
- **Verified / qualified, J budget:** all three budget checks passed, and the two 53-tool fixture values were **7,897** and **7,911**. These are the local byte-based estimator outputs (`CoordinatorBudgetTest.kt:44–62`), **not actual DeepSeek tokenizer or API usage measurements**. The reported 26/26 tool/store/budget slice is independently accounted for by 9 dispatch + 5 store + 9 BrowserTools + 3 budget.
- **Not independently attributable:** the archived 32/32 browser “engine sweep” log shows a total but not the selection of methods. Its exact count cannot certify a named subset; the fresh 36-case C/E sweep and 43-case J-focused sweep are identified above. Old output by itself also cannot pin a historical runtime or checkout. Earlier authorship, computer attachment and off-repo activity are not verifiable from Git.
- **Wrong or overbroad:** B’s universal mirror freshness and variable-in-result wording; C’s stopped-card/raw claims beyond the tested cases; D’s unconditional cross-process failure latch; E’s `new_tab` spelling and selector completeness; F’s whole-run cost implication; H’s general words/host coverage; I’s “current address” claim after history-only navigation. J’s ten minutes describes access lifetime, not guaranteed disk deletion. Host/JVM checks are not Android or site proof.

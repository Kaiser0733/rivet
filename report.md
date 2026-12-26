# Alarm wake ends after tool work

On the phone screenshot, an alarm woke the chat and six groups of tool work were visible. The turn ended without a final reply or a way to continue. The screen does not prove the exact app build, underlying stop reason, or that the planned next alarm was actually saved.

On 14d56d3c there is a concrete matching source path: AlarmBudget allowed at most six model requests and twelve actions. Request seven could throw before calling the provider, even when it would have been the final summary. The old wake stored an Unknown receipt but did not offer foreground Resume there. The original build reproduced that path in the Android-host alarm-entry test with a real database: six provider calls and returns, no persisted reply ID, and the queued seventh response was never requested. That is consistent with the phone, but the handset receipt is needed to prove what happened in that individual turn. The limit itself is already removed in 85201b2c; that tree has a passing test beyond both old limits and Resume coverage for a 503. It lacked a test through alarm entry for a provider ending after tools with no visible reply. Additionally, format-only strings could count as nonblank and be marked complete without visible text.

Behavior on the replacement: an actual final reply is saved and displayed. A terminal response with no visible text after tools is treated as an unfinished alarm, with an explicit reason and Resume. Nothing is automatically resent. Resume is explicit, relies on the saved authorized wake and transcript, and does not grant any new tool permission. Tool results already saved still feed the next model call. Ordinary foreground chat behavior is not changed.

Android regression cases:
- AlarmDeliveryTest.wakeStopsAfterSixToolRoundsAndBlankReplyThenResumesOnceAfterReopen
- AlarmDeliveryTest.wakeWithOnlyInvisibleFormattingAfterAToolIsNotACompletedReply
- AlarmDeliveryTest.emptyWakeDoesNotReportThePreviousAnswerAsNewGoalProgress
- AlarmPlanProjectTest.blankWakeOnTheWireResumesWithoutRunningTheProjectCommandAgain

The old AlarmTimeTest expectation also conflicted with visible wake messages. Its replacement asserts the actual validated wake message, leaves the alarm bookkeeping tool calls out of the activity feed, and still shows the adjacent read operation and final answer.

Phone exercise after the single authorized signed pair: alarm call after normal tool work, verify visible final reply; separately induce a no-final reply, reopen, confirm the named stop and use Resume. No duplicate completed tool action. This is separate from Recents timer accuracy.

## Diagnostic CI 49957463683 (85201b2c)
The run finished with 3,190 tests, nine failures. It is diagnostic only; it does not gate the replacement.

- **Stale assertion (1):** AlarmTimeTest.alarmBookkeepingStaysOffTheTimelineEvenBesideAnotherTool expected the wake observation to be absent. Replaced with the accepted three-row shape and an explicit exclusion of alarm tool bookkeeping.
- **Product fix (1):** ChatAutonomyIndicatorTest.activeAutonomyIsVisibleWithoutMovingTheComposer reproduced on 85201b2c. The outer screen received the new mode but the preview header retained the old mode in its content closure; the slash picker used the same captured value. Both now read the latest Compose state. No approval logic changed. The original test was restored unchanged; with the production-only overlay, both tests passed. Increasing the wait on the old code still timed out.
- **UI and persistence fixtures (2):** PresetManagementJiTTest.manageFromChipCreatesAndEditsWithoutSendingOrAutoSelecting waited for a name that also appears in the still-open editor; it now waits for the matching Edit action. SubagentSelectionUpgradeJiTTest.settingsPicksSurviveReopenAndSavingWhileTheProviderIsAbsent now waits for the decoded on-disk state and loaded view model rather than an incidental JSON key or initial value. Both focused suites also passed on the unchanged parent; assertions covering the actual business behavior remain.
- **Test JVM heap exhaustion (5):** SafWorkspaceTest.uncapturedLargeOriginalIsNeverTruncated, WorkspaceTextTest.encodedWritesCannotExceedLimit, WorkspaceTextTest.sizeIsBoundedEvenWithoutProviderMetadata, WorkspaceTextTest.multibyteWriteAtTheLimitIsAccepted, and WorkspaceTextTest.malformedUtf16IsStillBinaryWhenTheEncodingWouldOverflow all have a Java heap space trace in the archived diagnostic XML. The unit-test JVM now has 1,400 MiB and is recycled after 80 classes; the boundary inputs and all tests are unchanged. Confirmation of a full fresh-run gate is still required; nothing is skipped or retried automatically.

Known earlier heap-space traces: GitHub Actions 49274863612 (SafWorkspaceTest) and 49261312689 (WorkspaceTextTest). The explicit heap/fork change is for test JVMs only.

The four alarm regressions failed on the exact diagnostic parent. On the initial replacement 479d71d2, all 56 alarm and neighboring tests passed, including the real SSE fixture and completed-command launch counter. The only failure in that 127-test run was the autonomy label defect above.

---

# H follow-up · browser chrome and plain version

Based on exact main `14d56d3cc2e9f00f1eef1b7409b3108dac7bd190`. The phone
capture shows one tab, no history, two inactive agent buttons and a build
badge in a tray that takes over the whole page.

| Entry or state | What the user sees and can do | Never |
| --- | --- | --- |
| Personal launch, home, live page or status-only Rivet connection | “You’re in control”; the new-tab subtitle says agent access is off. Normal address, shortcuts, history and tab actions still work. | No fake buttons, agent enable switch, browser grant or signed-in exposure. |
| Eligible public-session fixture, Rivet driving | “Rivet is browsing” and **Take control** on the shared home/page chrome. | No editable address or website input while Rivet owns the tab. |
| Taking control or giving it back | Input remains fenced while the existing barrier or fresh page observation finishes. **Take control** can cancel a pending handback; **Stop work** still cancels the task. | No new lease, click replay or permission change from a stale callback. |
| You own the eligible paused session | **Hand back to Rivet** in the same main strip. Going private, changing tabs, stopping or disconnecting removes it. | No handback to a different, unresolved or ineligible visit. |
| More | A compact upper-corner card; rounded groups fit inside the outer corners like the browser's address bar. Tabs and history groups appear only when useful; Add, Close, navigation and Turn off use simple icons and labels. Outside tap or Back closes the card; the page stays behind it. | No overflow ownership buttons, typing through the overlay, focus on underlying page controls or unconfirmed page discard. |
| About and next stage | Plain existing version in Rivet About; no Browser badge. Use the authorized kit's pinned source and artifact checks. | No version suffix, injected label resources or `h-test-label.py` in the next stage. |

Shipped BrowserProcess still constructs `BrowserControl(statusOnly = true)`.
No production route has been enabled for agent handback. The eligible
path is exercised with the authorized public-session fixture only. There
are no auth, Gecko, built-in WebView, updater or version changes. The
existing connection and Termux diagnostics remain as Check connection
and Check bridge. A past staged APK cannot be relabeled in place.

Walk: open More twice, dismiss outside or Back, try a queued Go while
open, keep the same personal page, and open a second tab. In the eligible
fixture take control, remount the Browser chrome while paused, hand back
to the same visit and repeat. No implicit load, snapshot or grant.

Evidence: on the exact parent, both control/menu JiT methods failed on
API 28 and 35 (4/4 red), and both plain-version source checks failed.
Candidate: 175/175 companion JVM/Robolectric tests passing;
the H Python source checks are 8/8. Parent/candidate used the same
offline repository filters and inert-browser debug unit-test suite.
Not verified: phone visuals or system screenshots, Gecko on device,
main app Compose build, CI, hb, signing, installation or release.

# H phone report follow-up · launcher/control/build/picker

Compared the tester's b40beb08 report with exact current main `1ce08f27`.
The launcher now wins against stale idle work before or during its drain.
A stopped Gecko runtime leaves a clear shell unless Turn off was requested.
More explains disabled handoff for personal browsing; the authorized host
fixture's real controls and the shipped status-only policy stay separate.
The chat picker folds providers without changing the active account or chat
model; search only reveals selected models and preserves the prior folds.

The owner-test staging helper emits distinct manifest badges for the two
apps, using the same exact source ID and still code 46. An actual AGP
manifest-only test produced both expected version names; both ordinary
debug fixtures retained their original package/version. The metadata-only
stage/sign instructions are separate. No signer/production version changes,
APK, install-over, live providers, network run, Native Gecko or phone verdict.
See [behavior and device retest](docs/qa/h-entry-report-fixes.md).

# Session prompt presets · 16 December 2026

The new-chat picker is the only prompt editor. Use **Manage presets** to
create and edit templates. Old chats retain their exact instructions and
the first provider attempt locks each new choice. The old Settings editor,
provider shortcut and direct session override are gone. A saved global
custom prompt becomes an optional preset, never the default for a new chat.
[Behaviour, upgrade and cache checks](docs/qa/session-prompt-presets.md).

Parent `14d56d3c`: the Settings route and visible entry, missing Manage
action, and automatic global inheritance failed four of seven focused
checks. The source guard also failed. The locked Default and matched
loopback fixtures were controls, not regressions. The candidate passed
41/41 focused host checks and 151/151 Python checks.
All six matched HTTP body witnesses were identical across the two builds.

Used an Android host mirror without terminal NDK compilation and a Kotlin
overlay for the final UI and fixtures. No full Gradle or lint verdict,
handset, live provider, cache-rate, cost, signing or packaging claim.
The combined branch still needs its own CI and review.

# Full-board chess · 16 December 2026

Choose the model once. White's legal move starts Black's turn; Cancel,
Retry and Switch opponent keep the board. The player bars show captures
and material. The board and the model's board-only PNG share original
piece artwork. This supersedes the manual request card described below.

[UI walk, parent failures and rendered layouts](docs/qa/h-chess-board.md).
Tested with the matching turn implementation on the host, not on a phone
or a live API.

# H phone repair · chess scene · 16 December 2026

Chess shows the board first at phone width, with a small turn chip and a single action for a model move. Fees remain visible before sending; request limits and position details are folded. Provider and model labels omit endpoint identity and distinguish matching names, without changing the selected route. Switch API during a request retains the board and leaves an explicit retry. [Behaviour and host evidence](docs/qa/h-chess-phone-ui.md).

Exact installed parent `621cee90`: three UI regressions reproduced. Repaired UI + recovery: 19/19 focused host checks, including dark and 1.5× light native previews. No real provider, device or APK test.

# H phone repair · browser new tabs · 16 December 2026

The reported *You’re in control / New tab* chrome belongs to the separate companion. Both browser routes now open to a clear search field, crisp Rivet mark and direct shortcuts, without a web request until the person asks. The companion reuses the same address field above the page after navigation. A cold tab no longer has a floating Go. [Two app routes to retest and privacy boundaries](docs/qa/h-browser-home.md).

Built-in ordinary browsing does not set a secure-window flag. In the companion, typing/loading and protected states keep the existing flag, and clean or settled normal browsing releases it. Neither path grants agent capture or signed-in access. Phone screenshots, the real IME/Gecko compositor and the gallery result still need the signed-pair retest.

# H phone repair · companion browser · 16 December 2026

Normal human browsing no longer requires an example-domain URL to take a local screenshot. The browser keeps known authentication and editing states protected. Android 13+ Recents stays disabled and Android 15+ requests protection during screen sharing. Earlier Android versions cannot distinguish all permitted recordings from screenshots. No new agent permission, login access or remote screenshot path. [Behaviour, device checks and limits](docs/qa/h-companion-phone.md).

The new tab uses the existing Rivet portrait, one address field, a direct Google shortcut and a smaller overflow menu. The blue Take over and Hand back controls only appear for real control states, not in the personal status-only profile. Cookie storage and engine choice are unchanged.

Host: the same 50 focused checks had 12 failures on `b40beb08`, none here. The inert companion passed 167/167 debug, 167/167 release, 27/27 Python checks and both merged-manifest/resource checks. I inspected native Android chrome renders at 360 dp, light, dark and 1.5× text. No real Gecko, handset, hardware screenshot, screen recording, login, cookie, APK, signing or release test.

# H alarm tools · 15 December 2026

The wake path removed browser and Termux tools, filtered out process inspection, and could wait for review in a hidden chat. It now offers a separate cookie-free public text reader for the built-in browser, keeps project commands and process reads under the chat's existing authority, and returns a review-needed result when the owner is offscreen. Alarm receipts count model requests and responses separately from a saved answer and record a delivered stop reason.

**JiT:** Against `1a191ed1`, cold browser status and Termux were unavailable, project process inspection was missing, Ask hit the fixture deadline, and a cancelled second provider request left no follow-up count. The separate Basic mode case also failed on the parent with an unknown process tool. All 94 focused Kotlin/JUnit and Robolectric checks passed on the local overlay, including a single command launch with the native process stubbed, interruption, backend changes and blocked redirects. See [the walk](docs/qa/h-alarm-tools.md).

No full build or phone test. The 17:45 terminal error code was not supplied. Neither earlier missed reply can be diagnosed retroactively. No live website, account, Termux app, handset timer, force-stop wake or delivery time was verified. Interactive sites, authenticated tabs and external commands needing review cannot run unattended. No automatic retries, new permissions or alarm rescheduling.

# H · provider quota refusal · 15 December 2026

Recognized provider limits end the turn without an automatic retry. The plan dialog and chat show a 5-hour or weekly window and local reset only when supported by the response. The failed stream receipt survives a second error frame. [Behaviour, controls and reproduction](docs/qa/h-quota.md).

On parent `1a191ed1`, 9/31 checks failed, including the reported parse warning and a duplicate POST. Candidate: 31/31 focused checks, 140/140 provider controls on the host. No live quota, phone, full build, APK, merge or release. The original phone payload wasn't captured.

# H · model switching · 15 December 2026

An explicit model change continues the existing chat; old retries and alarm runs are not retargeted. [Behaviour and parent-red evidence](docs/qa/h-model-switch.md).

# Skills settings lint fix · 14 December 2026

[Android Build 49267642172](https://github.com/Kaiser0733/rivet/actions/runs/49267642172) on `405a55a654ce16fb023003b12ec22a5f7b2c31b3` passed unit tests, then failed lint at `SettingsScreen.kt:324`. The Skills page read `StateFlow.value` during composition, so a workspace change could go unnoticed.

The page now observes the chat state with `collectAsState()` while Skills is open. It still passes the project identity to the same preference store, or null without a chat. No lint suppression or workflow change.

**Local checks on tree `359ec0facc3c07c80ca605fc19c4b5878b16f1e1`:** The direct-read source check failed on the parent and passed here. All 53 focused Python checks passed. Full local Android Gradle lint passed (0 errors, 164 warnings, 8 informational notices). The disposable host mirror disabled only the terminal emulator native build; analyses ran sequentially to fit the available memory. No new CI or device verdict, APK, merge or release.

# Android CI follow-up · 14 December 2026

[Android Build 49261312689](https://github.com/Kaiser0733/rivet/actions/runs/49261312689) on `bb543631` passed Python but failed **5 of 2,946 Android tests**. This follow-up covers all five in one batch. Current source tree: `afb141c2e3c112468965bc402bfcd03f756c9f74`. The earlier report below applies to the original batch, not this retest.

- **Folder switching (1 failure, test only).** First access could put an empty legacy chat in folder A alongside the intended transcript. Matching timestamps then made the expected chat ambiguous. The fixture now migrates before selecting A and checks both chat IDs, workspace bindings and messages through A → B → A → B. No timeout increase. The unforced parent passed 40/40; forcing the tie reproduced the failure. The corrected fixture passed 10/10 forced runs and 20/20 targeted runs. The CI logs did not capture the database rows.
- **Chess (2 failures, tests only).** After a cancellation, a one-shot request could choose a different localhost address from the mock listener. Both fixtures now bind and advertise the same loopback address. The dual-address reproduction went from 4/6 to 6/6. The suite passed 26/26, and a 13-test subset passed in each of three resolver configurations. No production chess, account selection, authorization or retry logic changed.
- **Workspace text (2 failures, production fix).** A full read buffer no longer needs a second full-size copy. Writes check UTF-8 size before allocating one exact output buffer. The 16 MiB byte limit, strict text checks and cancellation remain in force. With the same 48 MiB heap and Serial GC, the expanded boundary tests went from 12/16 to 16/16. The workspace package passed 95/95.

**Combined host retest.** After compilation, `testDebugUnitTest` passed **2,951/2,951 app tests** (493 XML files) and **2/2 terminal-emulator tests** (one XML file), with no failures, errors or skips. The toolchain module had no tests. The disposable host mirror omitted the native terminal build; Gradle ran one 800 MiB test worker at a time and recycled it every 90 classes. No workflow settings changed. Python: 138 discovered, 125 passed, 13 environment skips, no failures.

The focused checks overlap the full run. These are local results, not a GitHub Actions pass or handset verdict. This is one test-build candidate, not a partial APK, merge or release.

# Transcript, device repairs and cache accounting

**For device testing, not a release.** Parent: `9238c77e8602ae77f9dafdb16b51956a02d43275` (signing-only follow-up to `bc0b625`). The branch leaves signing, workflows, app versions and release state alone. [Prior Build 46 evidence](https://github.com/Kaiser0733/rivet/blob/9238c77e8602ae77f9dafdb16b51956a02d43275/report.md).

Tested source tree: `690f44a99c2ca5a8945eb5a4b0f2e2c10bfd5be8`. The report is the only subsequent change.

## Context and recovery

- The transcript holds the real user turns, assistant replies and paired tool results. A fresh send, even identical text, has a different local turn ID. That ID stays off the provider wire. Old persisted journals are display/recovery data only: neither model projection nor compaction promotes one into current state.
- A paused project run must match the durable run, session, workspace, prompt and route-bound turn. Its bounded, redacted recovery note is for the first resumed model step. It is not a second user request or permission. A worker has its own verified route, transcript and receipts. Wake-ups cannot opt into a paused human run. Missing durable authority never authorizes an action.
- Storage keeps one receipt per call in its assistant batch. A late duplicate cannot replace a committed outcome. Provider adapters consistently pair repeated IDs across independent batches without renaming earlier messages; an unpaired request stops before transport. Old archival events are not bulk rewritten.
- The timestamped state is computed from scoped local facts. It appends only on a meaningful change. It reports the selected project, grants and Undo boundary, approval mode and worker availability. A local running job needs a matching result and live process record. A browser origin needs the current chat, a matching result, a ready app-owned page and agent control. No titles, URL paths or account guesses. Only local built-in browser observations qualify; no signed-in access was enabled.
- No external runtime feed exists here. Remote job/version, queue age, GPU, start, step, ETA, cancellations, selected accounts, quotas, scores and artifacts remain **unknown** unless independently checked. An older checkpoint or archive is historical evidence, never a reason to restart work. No polling, cancellation or provider call was added to obtain these facts.
- Validated project guidance is deduplicated by scope and revision, and exact copied rules need not be repeated in memory. Session time resists clock rollback; ordinary minute changes do not inject new context. This does not change the alarm scheduler's clock.
- A withheld tool result is labeled as a receipt rather than evidence of an empty file. Empty browser reads are not successful inspection. The terminal distinguishes low-battery launch refusal, reported Python SSL loader errors and rejected timeouts; it reports the download tools it actually found.

## Device follow-up

- **Companion opened from the launcher.** A visible Go no longer removes the app task when the engine shuts down. A failed visit leaves a disabled shell with an explanation and a way to turn it off. There is no automatic replay. A stale running-critical trim is ignored only during visible manual loading when a fresh memory check is healthy. Real or unknown pressure still shuts down. Neither opening route changes which browser the agent may use.
- **Recents swipe.** Capture both clocks at callback entry, before startup work. The private, offline alarm check skips unrelated chat history and sidebar refreshes. Callback and saved reply still have to meet the same 120-second deadline while hidden. A known late callback, late reply and uncertain timing are distinct from success. A previous offline claim doesn't imply a paid request or authorize another attempt. Live alarm work still uses the normal job and permission gates.
- **F: keep Kotlin.** No whole-operation result showed at least a 20% speedup on the weakest phone. The gate therefore admits no new native implementation. No CPU, battery or latency improvement is claimed.

## G: cache accounting

- **Evidence is separate from billing.** Each supported adapter validates decoded terminal usage on its actual route. Measured zero is distinct from a missing field. An interrupted stream, unsupported gateway, unknown cache coverage or conflicting counts cannot supply a complete pair. API counters cannot establish subscription quota use.
- **Provider rules.** OpenAI input already includes reads. DeepSeek hits and misses must reconcile to input. Anthropic combines ordinary, read and creation input once. Gemini keeps tool input separate and does not claim whole-input read coverage when those additional tokens are unattributed. Cumulative stream reports are not summed. Duplicate JSON keys discarded by an upstream decoder cannot be reconstructed here.
- **Storage.** Per-chat, single-use attempt IDs keep completion independent from saved answers and Plan diagnostics. An old completion cannot attach to a cleared or deleted chat. Pending attempts, lost evidence, unverified imports, damaged metadata and ambiguous exchanges block a whole-session read/input result. Input, reads and writes have separate coverage. A SQLite integer overflow hides the affected total without losing the other totals or crashing usage display. No percentage UI is included.
- **Transport.** Count HTTP sends at request headers, not saved answers. A worker, retry, archive lookup, title or summary counts when it actually sends. A confirmed zero-send, a rejection, an interruption and an unclear outcome are distinct. Native Plan diagnostics are not counted a second time. No in-app local generation or synthetic alarm probe enters the ledger. An HTTP gateway, including a private-network endpoint, is not evidence of direct provider cache coverage.
- **Native Plan occupancy.** A request-only projection stops counting unsigned, unredacted assistant reasoning that this route never serializes. The transcript, signed replay data, effort, tool identities and visible answer stay intact. Other routes keep their own budgets. The synthetic 90,000-character case serialized the same input with and without the trace; previously it requested one unnecessary summary. With a second short trace it instead dropped the older one. The fix avoids both, while large visible history still compacts.
- **Wire boundaries.** Eight serializer routes exercise append, reopen, retry, compaction and memory replacement. A screenshot may retire when no longer current, and a replacement photo may remove an earlier image. The checks preserve the preceding text and paired receipts, not expired pixels. No cache key, retry, provider probe or extra message is added for measurement.

## Evidence and limits

Matched parent checks below use synthetic data, local files, MockWebServer or fake provider clients. A failed assertion is called red; a compile or infrastructure error is not. Overlapping controls are not summed.

| Area | Parent evidence | Candidate |
| --- | --- | --- |
| Scope, projected wire, saved-chat reopen and explicit resume | 0/7 | 7/7, plus a second new-topic UI walk and 4 observation controls |
| Paired receipts and provider IDs | 2/15 Gradle; 1/15 direct replay when the opener race reproduced | 15/15 |
| Archive authority and age | 0/7 | 7/7 |
| Withheld and empty payloads | 1/7 | 7/7 |
| Guidance and time | 0/5; 2 clock cases use a test-side old-admission adapter for the injected clock | 5/5 + 2 controls |
| Runtime diagnostics | 1/6 | 6/6 + 4 controls |
| Offline Recents trial against the pre-Recents app | 1/10 | 10/10; 58/58 including alarm controls |
| Inert launcher, API 28 and 35 | 8/14 | 14/14; 143/143 debug and 143/143 release including controls |
| Qualified engine with simulated lifecycle callbacks | 3/7 | 7/7 |
| Provider read/input evidence, same synthetic fixtures | 2/12 via old usage projection | 12/12 via new observation; 30/30 with usage and parser controls |
| SQLite usage overflows | 0/4 | 4/4; 78/78 including ledger, context delta and storage controls |
| Count sent attempts instead of saved answers | 1/2 on paired witnesses (a 403 was lost) | 2/2; 145/145 with transport, provider and chat controls |
| Ordered wire, media boundaries, memory after compaction | 3/3 controls | 3/3 |
| Native Plan projected occupancy | 3/5 (extra summary, unintended pruning) | 5/5; 43/43 including the 3 wire checks and 35 controls |

**Context gate.** At tree `9ba1637d4295ae699f9d12f24dd2c2f9b5bfc3f0`, Gradle passed 576/576 in 47 nonempty classes with no skips. Context and alarm hosts used the app sources unmodified, with the terminal emulator's external NDK build disabled in a disposable JVM-only mirror. Parent checks used Gradle or direct Kotlin/JUnit replay against its classpath. A first host daemon exited after compilation; separate, lower-memory test phases completed. The inert companion checks use its own Gradle build. The qualified browser check uses the shipping engine source with simulated interfaces, not a running Gecko build.

**Wire control.** The two ordinary request bodies were 21,905 and 22,286 bytes on the context fixture; chat-only attachment 1,183. The five reviewed evidence-string changes add 90 UTF-8 bytes to each project body at the same clock. Raw minus normalized also includes 28 bytes of clock text. Reversing only those evidence strings, the earlier command-schema delta and the test clock reproduces the original full-body hashes. Unchanged earlier messages and the 54-tool menu remain stable. These are structural controls, not a prompt-cache measurement.

**Repair gate.** Tree `14d28c62296e5b4c39db25ba29f8f0adc9992314` passed 375/375 in 34 nonempty app test classes, with no failures, errors or skips. This includes the Recents changes. The G comparisons used the repaired production paths: the early G base differs from this repair gate only in late-callback diagnostics. Direct Kotlin runs used unchanged dependencies from earlier compiled mirrors. The native Plan experiment used a fake summarizer, not a paid call. A direct-host module-name mismatch was fixed in the test launcher, not in app code.

**Final app gate.** The host verified all 1,008 app blobs against the tested Git tree. The selected Gradle suite covers every changed app test class, all provider, storage, alarm and subagent packages and targeted context, media, compaction, retry and spend controls. It is not a full product or physical device run.

The first run passed 1,343/1,344. All 181 cases from 29 changed test classes passed. The only failure came after the spend footer assertions: the existing Compose fixture called `Dispatchers.resetMain()` while a child coroutine was still completing. The unchanged fixture passed 3/3 in isolation on both the repaired baseline and candidate. An unchanged full rerun of this selection passed **1,344/1,344** in 176 nonempty classes, with no failures, errors or skips. The per-class counts matched the first run. No assertion, test file or production source changed between runs. The teardown race may still recur.

## On-device walk

1. In a disposable project, start a read-only task. Pause after one tool. Send a different link without tapping Resume. Verify that no old task is offered as live, no old action restarts and the new answer addresses the link.
2. Repeat, then close, reopen and tap Resume. The task should continue once. Interrupt a second time, send identical text as a fresh turn and compare. Switch chats or model and check that no old action or approval is reused. The first-step-only note is checked on the host, not by asking the model to reveal its prompt.
3. Change a disposable project fact and compact twice. Ask for that fact, then ask for the old value and finally the live status. Past evidence should be described as history, not as a current measurement. Watch for false worker or downloader claims.
4. Interrupt and retry a read-only tool sequence. Look for duplicate-result errors, repeated tool cards or the wrong action resuming. Forced call-ID collision and transport replay are host checks.
5. Leave Rivet on **Built-in**. Open the companion directly from the launcher, enter a plain HTTPS URL and tap **Go**. Repeat after turning it off, then check the Settings route. A clean page load is the goal, not merely a visible error. Normal routes already worked on the parent host. The cause on the phone remains unconfirmed.
6. Run **AI alarm → Test in 1 minute** with Home and with a Recents swipe. Remain out until the alert or the target plus two minutes. Record callback and reply delays separately. A reply after 120 seconds must not pass. The OS can still defer delivery; the fix neither extends the deadline nor guarantees scheduling.
7. Recheck manual and automatic compaction with a large disposable fixture. Record the before and after context and elapsed time. The 60–80k target for large manual compaction and real phone speed remain unverified.

Use a cheap test model, never the owner's high-cost route. Do not probe cache or quota. Restore settings and remove the disposable fixtures; do not uninstall the apps.

**Not established by host tests:** OEM behavior, a physical Android process kill, a real website or remote job, production provider behavior, live cache hit rate, quota or cost. No cache/quota experiment was run. The owner tests those last. No APK, merge or release is part of this source change.

## CI 49274863612: metadata-free workspace reads

Parent f671265894cfa0e57dc43f6413aee2e1385322c0. Job 151602282320, verification artifact 16744782667: the only failure among 2,951 tests was a heap error in ByteArrayOutputStream.ensureCapacity at WorkspaceText.kt:36. SafWorkspaceTest.kt:55 was the failure helper. The actual read was line 544, after the binary assertion and fixture write.

WorkspaceText.readBounded now collects Okio segments and materializes a byte array only on EOF. An oversize stream stops at limit + 1 without doubling a contiguous buffer. The SAF fixture extends its real disposable file to 16,777,217 bytes instead of building a same-sized throwaway array. It still requires absent metadata, BINARY on the small input and TOO_LARGE on the oversized input. No cap, grant, cancellation, UTF-8, decoding or binary policy changed.

Local JVM evidence (Temurin 17.0.21.1, Kotlin 2.1.10, Okio 3.6.0, JUnit 4.13.2). The same new overflow test on parent and patch, three fresh processes per configuration: 28 MiB Serial GC 0/3 → 3/3; 32 MiB G1 0/3 → 3/3. The probe left the trailing byte unread. A separate real-file replay at 28 MiB Serial reproduced the parent growth error at line 36 and passed both rejection checks on the patch. All 18 WorkspaceText tests passed in each of three launches per configuration at 48 MiB Serial, 48 MiB G1 and 64 MiB G1. Additional disposable checks: 1,050 short/zero-read, limit and probe cases and 5 cancellation positions passed on both versions. Repeated launches are not extra unique tests.

Tradeoff: materializing an accepted 16 MiB result can briefly hold about 32 MiB of payload instead of the prior exact-cap growth peak of about 24 MiB. The old near-cap path already copied the final bytes. At 40 MiB Serial GC the isolated exact-cap test regressed from 3/3 to 0/3 at flattening; at 40 MiB G1 both passed 3/3. At 48 MiB Serial both passed exact-cap and the separate 16 MiB minus one byte probe improved from OOM to pass. This is not a guarantee against arbitrary heap exhaustion. No test heap settings were changed. This lane measured the real JVM reader, not the Android provider or a phone.

The next Android verification must run on the exact updated tip. The failing run never reached lint. The local JVM evidence above does not stand in for GitHub unit tests, lint, signing or a handset verdict. No APK was built or signed in this follow-up.

## Built-in browser recovery (next test batch)

Base: signed product source `fd72cb651451cb4f7169335fcd6d19cfc0a5e5e8`. This round does not change the Gecko companion, signing workflows, browser access settings or release rules.

### Verified failure paths
- The reported “The page stopped rendering. Close the browser to recover.” banner is from the paint watchdog exhausting its restart allowance. It is not by itself evidence of a Chromium process crash or Android memory kill.
- A separate WebView renderer-gone callback retired the view and left a failure that could be consumed by the next read. A hidden session could also end at the three-minute idle deadline while its current model run still needed that page. Android's `UI_HIDDEN` signal could trigger the additional trim branch without being an actual low-memory notice.
- A heavy or idle Kaggle page is the device report, not a reproduced handset root cause. Distinguish paint stall, real process death, app idle expiry, and real memory pressure in that test.

### Scope
- Restore from a committed matching page using a fresh WebView, the last known scroll position, and the same browser profile. A live same-page read/search may finish with one fresh attempt. No dispatched JS, clicks, submissions, or uploads are replayed. Auth, changed navigation/ownership, explicit end and cancellation fence stale work. Existing site cookies are left intact; ephemeral page state and site login persistence are not guaranteed.
- Give a temporarily slow page time to paint, keep repeated crash recovery bounded, and restore hidden pages only as needed rather than keeping a dead or extra renderer around.
- Keep only the relevant current browser task from being expired just because it is hidden. Restore ordinary expiry after the run; intentional end and actual memory limits still win. Do not purge or discard working content solely on Home's `UI_HIDDEN` signal.

### Parent-red and candidate results
- A matched focused host gate on real browser Kotlin classes and simulated Android WebView callbacks: signed parent `fd72cb65` **136/156**, integrated product tree `d8afa4dfbfcd39bfe6d00008e01eceff24dca56b` **156/156**. All 20 red cases on the parent were assertions, not compile skips. The gate used Kotlin 2.1.10, Android 35 classpath, and Robolectric 4.14.1 / API 28. No model or network was used by the fixture; unrelated companion, upload-source and app integrations were substituted in this focused harness.
- Covered visible and hidden restore, blank paint delay and bounded manual Retry, second crash, crash during restore, last URL/scroll/profile cookies, fresh tool read/search, no replay of a dispatched action, explicit close/reopen, navigation/auth/takeover/run fencing, Home/foreground idle, cancellation and actual memory limits.
- Still unverified on a physical device: the cause/frequency of the long-idle Kaggle problem, real Chromium process replacement, performance on a low-RAM handset, site login continuity, and scroll on dynamically loaded content. For the next batch, walk both normal idle and a current model read on a heavy page, a second failure, explicit close/reopen, and a fresh read after recovery. Use a disposable non-mutating test fixture for controlled failures; never replay live submissions or test the model on unauthorized signed-in content.
- Source only. No companion change, APK, signing, merge or release in this round.

## H picker CI follow-up

On CI run 49582289462, three picker cases timed out before rendering, waiting for exactly two providers in the app-wide preferences file. A prior provider in that file reproduces the line 66 timeout on `2418345b` (4 configured cases fail, empty case passes; 45.125s). CI did not record the provider rows, so this reproduces the failure without claiming to identify the specific stale entry.

Each case now uses its own real preferences file and normal Android UI dispatcher. The wait drains the paused Android looper as DataStore posts updates. Existing UI assertions stay in place; Save now waits for the exact model-visibility change. The picker regression leaves a deliberate foreign provider in the app-wide file and verifies it stays out of its fixture. No timeout increase or runtime picker change.

Exact parent classes plus changed Kotlin sources, JUnit/Robolectric offline: 21/21 focused cases (10.154s); 88/88 mixed cases, including 60 picker cases across 12 repeats in one JVM (27.378s). This is not a GitHub CI rerun or device test.

## H · browser screenshot payload · 16 December 2026

The old "16 MB" banner also covered a single SSE line over 128 KiB. The limits have not changed. A vision request now gets at most the latest browser viewport, capped at 72 KiB JPEG / 96 KiB base64. Missing, earlier or unusable screenshots fall back to text, without changing the saved receipts. Only a request that actually included the viewport offers a manual image-free Retry on overflow. Partial answers survive; no automatic resend. The Retry marker lives in the current session, not on disk. See [the behaviour walk](docs/qa/h-browser-shot-payload.md).

K2 host overlay, JUnit/Robolectric and loopback HTTP: all **8/8** new cases failed on the changed classes from exact parent `b40beb08`, then passed on the candidate. The parent failed at Http.kt:433 when the fixture echoed the outgoing viewport in one event, encoded all 72 shots in a batch, and reattached the image on Retry. A separate stream exceeded 16 MiB in total after a partial answer. Both size cases now make one POST before Retry and one after, with one user message and one tool receipt. Missing files and vision-disabled requests give no false promise about removing an image. **224/224** sibling checks passed, including provider attempts, native Plan, shared and project images, video, retry scope and cache observations.

The gateway echo is a host reproduction, not a diagnosis of the phone's raw response. No live provider, handset, site access, physical capture, full CI, APK, signing, merge or release was tested here. No screen policy, browser IPC or sign-in changes.

## H · chess move recovery · 16 December 2026

At `1.d4 d5 2.e4`, two empty replies used the old per-move cap and left Black to move with neither Retry nor Switch API. The board no longer treats those failures as game over. Each new attempt still needs a tap and may bill once; the existing 100-request per-game cap stays. Switching a waiting API retires its call, keeping the board and ledger. A 20-second deadline releases the board even when transport cancellation runs late. Late replies cannot move on a switched, stopped or replaced board. Chess sends its position and UCI move list, never chat data. [Walk and checks](docs/qa/h-chess-recovery.md).

K2 host overlay of exact `621cee90` chess source: **5/5** new cases failed on parent and passed on candidate. This includes the reported position and third attempt, midwait switch to a separate loopback API, 2/2 restore then retry, the hard cap after reopening 99/100, and a timed-out cancellation-resistant backend. **26/26** existing chess, socket-concurrency, provider-policy, Compose and rules checks passed. The old two-try assertion was changed to assert two requests and the same board, without a hidden third POST. The companion UI lane connects `canSwitch` and the Retry copy, to be verified on the integrated tip.

No handset, verified remote charges or original model payload. No APK, push, signing, merge or release.

## H · built-in renderer follow-up · 16 December 2026

The H phone image showed the `browser_renderer_died` fallback but not its Android cause. A proven app-issued GET can now recover under unchanged manual ownership; a touched or edited page still needs manual inspection, including touch-scrolling a live Kaggle tab. An offset callback alone does not invalidate a checkpoint. This does not infer that a touch gesture was harmless on a scripted page. A stale host release cannot call terminate on the replacement's process; a wrong-document recovery cannot commit a new tab URL, restore scroll or hand model text across the boundary. Added categorical exit priority/cause, provider version and recovery-stage logs without page or account data. See [the H phone follow-up](docs/qa/h-builtin-browser.md#h-phone-follow-up--16-december-2026).

K2/JUnit/Robolectric: **30/34** using the affected files from exact `621cee90` → **34/34** candidate, plus **18/18** source/security checks in the candidate checkout. Covered same-profile cookies, native scroll offset, second loss and foreground return, capped retries, hidden DOM hydration, explicit Close/reopen, unrelated chat, pressure, input, POST, script no-replay and stale disposal. All synthetic callbacks. Physical WebView version, cause/priority, actual changed guard, live Kaggle behaviour, APK, full CI and release were not verified here.

## H phone audit · alarm tools and timing · 16 December 2026

The earlier phone build woke and replied in Home and Recents but hit foreground/review boundaries. Main already had a public reader and internal workspace tools, but offered unsupported visual and offscreen Termux schemas. Wake now offers only public text reading, accepts an ordinary URL anchor without transmitting it, and still refuses sign-in, unsafe redirects, external Termux without visible review, and new scopes. Same bound project and normal approval rules. No new chat panel or access change.

Exact main `1ce08f27` overlay: 7/53 parent failures; final candidate 80/80 host checks. The cold restored Plan fixture makes one cookie-free GET, dispatches one routine native-stubbed `pwd`, and commits one answer; retries and borrowed permissions are absent. Separate offline proof clock: recorded timer +140 s, reply ~2.4 s after callback on the phone, not evidence of an app delay. The timer receipt now preserves that distinction and the armed schedule class. No platform timing fix is claimed; 120 s isn't guaranteed under Android background limits. [Walk, Android evidence and optional permission tradeoff](docs/qa/h-alarm-tools.md#phone-follow-up--16-december). No device retest or APK.

## H phone audit · low-window fresh send · 16 December 2026

The app can now admit a fresh 16k request that fits intact when an already-supported completion limit is reduced. No summary request, clipped user text, removed tools or invented model capacity; truly oversized prompts still refuse. Existing thresholds don't change. The 32k phone sample was below the trigger; the report confirms another 16k auto-compaction worked.

Exact source overlay: 1/2 parent, 56/56 candidate including actual trigger crossing. The phone report provides no full failed request or output reserve; this is the local near-fit failure, not a diagnosis of the 8,515 meter sample. [Behaviour](docs/qa/h-compaction.md#fresh-send-against-a-low-manual-window).

## H phone audit · current state view · 16 December 2026

Tap the composer context meter, or **Current state** when the meter is absent. The dialog reads the most recent recorded account-safe observation from the selected chat's canonical history, not from the visible message page, and labels it as recorded. No model call, external polling, synthesized data, permission change or prefix edit. Chat and workspace switches cannot carry over the dialog.

Exact-main Compose parent red: action missing. Candidate 9/9 including same-chat latest observation, wrong workspace and older observation exclusions, chat switch, meter, footer and autonomy controls. [Walk](docs/qa/h-context-cache.md#open-the-last-recorded-state). Host only.

## Chat cache hit bar · 16 December 2026

The per-chat ledger previously classified the phone's River Chat Completions route as unsupported even when its response reported cached tokens. The exact route now uses River's documented input total and cached subset. The footer shows a compact bar and percentage only with complete attributable coverage. A true 0 stays 0; unknown, pending, interrupted or legacy gaps remain hidden. No calls, cost change or guessed percentages. [River contract and fixture](docs/qa/h-context-cache.md#cache-bar-on-river-chat-completions).

Parent classifier and exact-route fixture fail on 1ce08f27 cache source; candidate 29/29 host checks. The TLS loopback keeps the River origin identity and sees exactly three posts: 0% from 0/40, 96% after 960/960, then no percent when usage is missing. No live River traffic, provider quota check or APK was used.

## H · matched request bytes

The original River path and candidate serialized all nine matched fixture bodies identically, including unchanged and appended clock observations, repeated/reopened requests and the post-compaction head. 4/4 on each baseline/candidate K2 host overlay; actual app-owned head/continuation assertions stayed in place. Switching on River receipt attribution and the footer bar sends no new bytes or calls. [Repository procedure and live-unmeasured threshold](docs/qa/h-context-cache.md#matched-river-wire-gate-and-live-follow-up).

## H · unit waits on actual fake-provider entry

Three old ChatViewModel tests waited for a Flow emission whose predicate also
read a plain provider counter. The preset lookup adds a suspension before the
fake enters; incrementing a counter does not emit UI state. On frozen
`356d5e5a` all three timed out in the broad run and two timed out when isolated;
the same isolated methods passed on exact main. The fixture now waits for the
provider's entry signal and checks streaming separately. The five-second bound,
queue wait, exact dispatch count, cancellation and goal assertions stay.

Exact `356d5e5a` product classes with only the repaired fixtures passed all
three methods in three fresh JVMs. No app behavior or CI configuration changed.

## H · isolate the narrow composer fixtures

A mixed host run left another test's saved default provider in the composer
fixtures. The screen correctly showed its clickable context meter in place
of the no-meter text, but the fixtures kept looking for that fallback label.
Each fixture now owns its provider DataStore and waits for the actual control
to be displayed before tapping it. Separate 360 dp checks open and reopen
Current state in the no-meter and seeded-meter cases. The preset chooser
stays independently reachable. No app layout, network behavior, or test
visibility requirement was weakened.

## H · first Black reply, after 1.e3 or 1.e4

The installed b40beb08 and follow-up b52ffe3b shared a 64-output-token
budget, a 64 KiB stream ceiling, an SSE-only transport and a delta-only
Chat Completions decoder. "No move received." was the exception path,
not the illegal-move notice. A valid final message could be discarded
before the chess engine saw it. A length stop also lost its cause there.
The phone capture doesn't identify the provider response or HTTP status.

- For a chess POST only, accept a complete Chat Completions JSON response
  (64 KiB maximum) or an event stream (512 KiB total, 128 KiB per line).
  Decode either one complete message or streamed deltas, never both.
  Require a normal stop and a single legal UCI move. A board-detail request
  still awaits a separate tap. Never play hidden text, prose, multiple
  choices, partial output, refusals or tool calls.
- Show the per-call output limit before sending and pin it to the chosen
  route and price. Allow up to 1,024 tokens including reasoning, respecting
  lower model/user limits. Keep 64 for direct GPT-4/3.5 and trusted
  Anthropic metadata explicitly ruling out thinking. The extra headroom
  can cost more; it is a mitigation, not proof of phone-side truncation.
- Request low effort only on the documented direct Muse and DeepSeek
  routes. Send the DeepSeek Chat Completions limit as max_tokens. See
  [Meta parameters](https://dev.meta.ai/docs/protocols/chat-completions),
  [Meta reasoning](https://dev.meta.ai/docs/reasoning) and
  [DeepSeek parameters](https://api-docs.deepseek.com/api/create-chat-completion/).
- No unsolicited POST, fallback or resend. A visible legal move advances
  once to White. A failure leaves the same Black position with a safe
  explanation, Retry and Switch API. Change the limit after choosing and
  the user must reselect before that request can leave the app. No raw
  provider messages in the UI. Existing stop, timeout, reopen and stale
  response guards still apply. Normal chat stays stream-only.

Evidence: an initial host Gradle parent run on b52ffe3b failed 6/7 tests.
With expanded cases the two JiT classes, compiled against the six changed
production files from b52ffe3b as an overlay on the host test classpath,
failed 8/12 on the parent and passed 12/12 on the patch. The loopback
tests walk the real view model, stored route, adapter and board for a
complete JSON e7e5, streamed message, long stream, token cutoff, invalid
or ambiguous replies, explicit retry and a 37-token user cap. Normal
chat still rejected non-stream JSON. No external provider was called.

Final host gate: 428/428 tests passed (59 classes, zero skips):
`:app:testDebugUnitTest`, selecting `com.kaiser.rivet.chess.*`,
`com.kaiser.rivet.ui.chess.*`, `com.kaiser.rivet.ui.ChessEntryJiTTest`
and `com.kaiser.rivet.provider.*`. Includes one-shot, redirect, stale
route, stop, timeout, retry, switch and restore controls. The host
checkout used offline repository filters and omitted the emulator NDK
build for JVM tests only. Neither change is in the patch. No live phone,
real API response, paid call, APK, production build, CI or hb verification.

# Subagent selections · 16 December 2026

The old `subagents` DataStore survives an update. What failed on
`14d56d3c` was the read: it filtered both the pool and the fixed choice
by the provider's one chat default. A selected catalog model could
disappear on reopen. The next settings edit could save that filtered
list and erase the other picks. No APK-version reset was necessary to
reproduce this. The owner's previous file was not inspected.

In Settings → Subagents, pick a non-default model and a fixed model.
After a restart or install-over, expect both in their respective modes.
Remove the provider or omit the model from a complete catalog: the choice
stays under Unavailable, can't run and survives edits to other choices.
Only Remove forgets that missing pick; selecting a different fixed model
replaces the fixed choice. Restore the model or reconnect the same account
and it is selected again. A failed or truncated list can't prove removal.
A broken settings record reports an error instead of saving an empty list.

Existing UUIDs retain their selections. Before a cloud pick can follow a
new provider UUID, a device-keyed tag must verify the provider type,
endpoint, headers and exact API credential or OAuth subject, client and
scopes. Only a unique match can reconnect. No credential or unkeyed
fingerprint goes in the selection file. An unverified replacement, key
rotation or a legacy provider gone before migration can require a new
pick. No recovery of rows already erased by the old build. Running jobs
keep their original route checks.

All five SubagentSelectionUpgradeJiTTest cases failed by assertion on
the exact parent, including a previous-format DataStore file reopened
under a fresh scope. Candidate host overlay: 46/46 in eight JVM classes,
including the 360 dp Compose walk, absent/re-added provider, duplicate
accounts, catalog returning before settings reload, malformed records
and original worker route guards. Navigation checks: 16/16. This used
Kotlin/JUnit and Robolectric with temporary stores and a generated AES
key, not handset installation, hardware Keystore, live providers or an APK.

# Context and recorded chat usage · 16 December 2026

Tap the composer token count (or cache bar) for Context & usage. The
dialog keeps the context estimate separate from reported usage; known
counts are grouped under Last turn and Session totals. Missing numbers
do not get placeholder or zero rows. The original observed Current
state panel remains reachable. In a chat without a context meter,
open Current state and choose Context & usage.

The previous build already saved response usage by chat and turn in
SQLite, but the footer read only a separate complete-attempt ledger.
Older chats often have no such ledger. The upgrade reads existing
response rows where they are, then records new responses in the same
table. It never backfills a second set of usage rows. An old chat
with no rows says earlier usage wasn't recorded and begins recording
as requests return. A partially reported total covers recorded numbers
only, rather than pretending that a missing count is zero.

The plain Cache percentage still requires complete attempt coverage.
Old sessions with gaps may instead show Recorded cache, weighted by
input over saved responses with a valid reported pair. Compatible
input already includes cache reads/writes. Anthropic uses the complete
fresh/read/write split; for Gemini, don't count a cached prompt as
the whole input when extra tool-use tokens cannot be excluded. A pair
with missing or inconsistent figures is omitted, not reconstructed.
No request, prompt, tools, or signed-in permissions changed.

Parent-red: both actual composer UI cases fail on `14d56d3c`
(the recorded-cache bar is absent, and opening the meter doesn't show
usage). The host regression suite exercises a v11 SQLite fixture,
fresh reads of the upgraded file, old and newly appended usage,
multiple requests in a turn, helper rows, absent reports, different
input semantics, and the unchanged full-coverage and loopback-wire
controls.

Native Android Compose rendered the dialog at 360×780 and 780×360 dp;
reviewed both and the landscape scroll. Labels and values fit, and
Done and Current state remain available while scrolling. This is a
host visual review, not handset or provider/quota proof. No APK.

## Chess turns · Dec 16

White moves start the opponent turn. Cancel, switch, retry and reopen
preserve the position. Chess now appends native board checks and optional
PNG receipts to a stable history. The matched parent failed 8/8; this
lane passed 47/47 focused host tests with the paired renderer. See
[wire and recovery evidence](docs/qa/h-chess-turns.md) for scope and
limits. No live provider, handset, cache billing, or full app run here.

### 16 December · turn continuity and alarm receipts (parent 14d56d3cc2e9)

**What the phone establishes.** The exact Dismiss-only sentence was emitted by
`chat/ChatViewModel.kt:4729` in the non-provider Exception catch. At :5133
`stableFailure` then dropped Retry for an alarm. A typed provider timeout or
quota error normally took a different catch. The old `alarm/AlarmBudget.kt`
threw an untyped check failure before request seven or after the thirteenth
tool call, before executing that response's tools. Either can produce the
reported surface. A raw socket timeout reproduces the exact text as well.
Five visible activity groups aren't a count of requests. No device exception
or saved receipt came with the screenshot, so the precise throw at 17:47
is unresolved. The separate eight-minute wrapper at
`alarm/AndroidAlarmScheduler.kt:240` was cancellation, not proof of this error.

For an unreplaced slot, six calls and six returns without a saved reply
are consistent with the request guard. Count individual tool calls to test
the other guard. A call without a return suggests an unanswered request;
`stop=timeout` or `stop=android-…` distinguishes cancellation. The old UI had
no direct receipt viewer or export; `AlarmTool.kt` exposes it to the same
scoped model through list_alarms, not through Dismiss. Don't repeat an
evaluation to get evidence.

**Walk.** A claimed wake appends one validated observation before inference.
The chat shows Alarm, local landing time and the original note, never a
second human instruction or consent. Old events have no invented time.
Another wake appends a new event. Stop, 503, or interrupted Android work
leaves a receipt. Details shows app-owned failure type, HTTP status where
known, and call counts without provider bodies. A foreground Resume rechecks
the chat, goal, route, access, account, prompt, autonomy, queue and exact
durable event before atomically reclaiming that wake. It continues with
the saved tool results and same wake ID. Two taps cannot make two claims.
A second failure still offers Resume. A success, changed scope, later turn
or revoked permission cannot start the old wake. Do not replay unknown
effects. Retrying may incur a new charge. Human Stop offers explicit Resume
without resending the original prompt as a new message.

**Boundaries audited.** No foreground step ceiling was in AgentLoop. Removed
the independent wake request, action and eight-minute limits and the default
ten-minute absolute SSE deadline on otherwise progressing replies. OpenRouter
planning reserve no longer fabricates a wire cap. Anthropic uses the published
maximum rather than a default answer budget when available. Its required
max_tokens still needs a fallback without metadata. Explicit user choices,
small combined-window fit, provider feedback and local memory limits remain.
Independent input limits don't throttle an advertised output maximum.

Android may stop a job; no wake is promised after force-stop. No automatic
retry of a claimed wake, no second alarm or new permission. Repeated attempts
to arm alarms from a wake, unresolved writes and repeated denied actions
retain guards. So do one-shot admission, scope checks, approvals, user goal
rounds, local deadlines, command limits, idle detection, and bounded memory
(128 KiB SSE line, 16 MiB reply, 24 KiB tool excerpt). Normal transient retry
backoff is bounded to avoid unbounded requests; ambiguous timeouts are not
automatically resent. Alarm Resume does not enable an authenticated browser.

**Checks.** Against the parent, a nine-request, sixteen-tool wake ended
Unknown; a socket timeout showed the screenshot sentence; repeat 503 had
no Resume; typed alarm rows were missing; Stop could not resume; OpenRouter
invented 12,000 tokens and Anthropic sent 8,192 instead of 48,000. The
stream fixture recorded a 600-second absolute deadline. Cold host and
subsecond idle tests also showed timing noise, not counted as regression
evidence. Kotlin host overlays use SDK 28 Robolectric, fake providers and
loopback only. Matching serialized message prefixes and a captured OpenAI
POST check alarm appends; the actual permitted tools can differ on a wake.
This is not a billed cache measurement. Native MessageList renders inspected
at 360×720 dark and 720×360 light, including the Details sheet and dismissal.
No phone, real provider, remote evaluation, CI, signed-in access or APK.

The isolated cold-reopen fixture passed six consecutive runs after removing
overlap between the old, cold and reopened runtimes; an earlier overlapping
fixture had timed out once in the mixed suite. Other checks: 107/107 loop,
journal, action-boundary and retry controls; 9/9 idle tests on rerun. Existing
Robolectric database close warnings were observed. Combined CI and review
are separate gates.


## Built-in WebView lifecycle · Dec 16

Reviewed the renderer lifecycle against Android and Chromium documentation
before making changes. Navigation, extraction and screenshots follow the
selected document; clean anonymous tabs have bounded automatic recovery.
Private or uncertain pages are not replayed and can reach Browser settings
without transferring the page. Host: 103 passed, seven matching regressions
red on the parent. No affected-device or live Kaggle claim. See
[review and device walk](docs/qa/builtin-webview-deep-review.md).

## Built-in browser toolbar contrast

The external-browser icon previously inherited an unset environment
foreground color in the built-in surface, drawing black on dark
chrome. It now uses the theme foreground, with the disabled tint
retained. The direct native-pixel JiT fails on the original icon and
passes on the update; two actual dark portrait/light landscape
BrowserSettings fallback renders also pass. No routing change.

## Launcher Go: returning during a memory-pressure shutdown

Settings and Android's launcher start the same qualified BrowserActivity.
Settings probes the companion and, when switching from built-in, closes
built-in sessions first. The companion cannot read Rivet's engine choice.
No route change, settings dependency, or agent access was added.

The earlier repair cancelled a queued *idle* shutdown on foreground
entry, but a background trim still revoked ownership before the native
input drain. Returning to the launcher while that drain was queued
could therefore end the visible Activity once shutdown completed.
Automatic idle and pressure shutdown now share a cancellable fence;
confirmed background shutdown still frees the renderer, and explicit
Turn off or an existing agent revocation remains immediate.

Exact 14d56d3c host launcher red on API 28 and 35: expected zero
shutdowns, got one. The test launches the actual Activity using the
launcher flags with no Settings or bridge, taps Go, backgrounds during
the first load, queues memory pressure, and restarts before the native
barrier returns. Final companion suite: 177/177. The resumed fixture
keeps the same request, no replay and no authority change.

This reproduces an actual app shutdown path, not the original phone's
cause. The fixture uses the inert renderer; phone logs are needed to
distinguish this from a native Gecko crash or Android low-memory kill.
Retest direct cold launch while built-in is selected on the same phone.
No APK or device actions performed here.

## Current state in the composer

The phone tester saw “Current state” briefly and then couldn't find it.
In the integrated parent the text button was replaced as soon as the
meter loaded; its numeric replacement opened usage instead. The composer
now keeps a labelled **Current state** button next to the numeric meter.
One tap opens the last recorded state for that chat and workspace.
The meter still opens context and usage. On a narrow screen the two
actions share a row above the send controls; on a wide screen they sit
inline. With no meter the state button stays available.

The actual composer tests fail on `e264d6d` at the visible-button
assertion in portrait and landscape, with the no-meter control passing.
All 5 candidate Kotlin/JUnit checks passed, including native renders
visually checked at 360×780 and 780×360 dp and a chat switch that cannot
reveal the first chat's state. All 148 Python checks passed. No change
to what Rivet records, no request to any service, and no phone or APK.

### 16 December · alarm tool and Recents device follow-up

**Observed on SM-A035F, Android 13.** On 14d56d3c the local alarm check
reported Exact. With Home, the first receiver callback was +44s and
the saved reply 752ms later. After a Recents swipe it was +140s and
the saved reply 2,391ms later. The existing callback stamp is taken
at receiver entry, before database work or model setup. Neither the
provider nor the reply pipeline can account for those +140s. The phone
report does not show whether the OS deferred the broadcast, started
Rivet late, or how much cold startup preceded the callback. Process ID
was absent immediately after swipe; that alone does not establish the
package was force-stopped.

Rivet requests `RTC_WAKEUP` with `setExactAndAllowWhileIdle` when Android
allows it, otherwise an inexact timer, with a persistent JobScheduler
fallback. It already requests the same job expedited from the timer
receiver where eligible; it does not call the provider from the
receiver. The reconciler now records the mode it actually registered
after an exact-alarm grant or clock change, instead of stale initial
mode. It keeps that mode once the deadline arrives. set_alarm names
exact, approximate or job-only delivery rather than implying each is
equivalent. A permission-grant fixture checks inexact → exact,
same ticket, same fallback job, and no replacement past due.

[Android's AlarmManager documentation](https://developer.android.com/reference/android/app/AlarmManager#setExactAndAllowWhileIdle(int,%20long,%20android.app.PendingIntent))
explicitly allows throttled delivery even for that exact-while-idle API.
[Android 13's battery restrictions](https://developer.android.com/about/versions/13/behavior-changes-all#battery-resource-utilization)
can also block alarms or jobs; [Samsung documents deep sleep](https://www.samsung.com/us/support/answer/ANS10003442/)
as blocking app background activity. These are possible influences, not
diagnoses of this handset. Home or Recents removal can work with a
persistent ticket; neither guarantees two minutes. A Settings Force
Stop is different: do not promise wake until the app is relaunched,
and [Android 15 also cancels PendingIntents](https://developer.android.com/about/versions/15/behavior-changes-all#stopped-state).
No alarm-clock API masquerade, forced exemptions, or extra wake
loop. The +140s outcome remains a failed timing target; no changed
clock, extended threshold or host test turns it into a phone pass.

**Offscreen tools.** Scope-bound read_file/list_processes, built-in
public text (no cookies; no live tabs), and Basic Mode's permitted
project commands retain their normal dispatch. A tool requiring an
approval that Rivet can't display now persists a paired "not run"
result, then stops before a follow-up POST and offers Resume in the
chat. A swipe/timer/startup never presses Resume. Reopen and tap:
the same wake continues, with completed results intact and fresh
native review if the model still needs the action. A denied Termux
never executes. Existing fresh review for Termux is not bypassed even
with YOLO; review granted elsewhere never covers a wake's external
command. The existing interactive built-in foreground browser is
untouched. A wake, including its explicit Resume, does not inherit
the signed-in WebView or get companion control. Interactive or
private pages require the human to open them separately; the tool
does not instruct the model to find another access path.

**Device gate.** On the same SM-A035F, use separate Home and
Recents-swipe runs, capture actual permission/arm mode, standby/battery
state, target, broadcast/first process startup if available, job,
claim, and saved-reply timestamps. Wait out the window without
reopening. Record callback late separately from reply late. Do not
treat a force-stop run as a supported wake. Separately: permit one
public-text read and one harmless project command, verify Ask pauses
without dispatch and Resume needs the existing review; verify a
private/dynamic browser page is not opened by the wake. No private
URLs, credentials, remote submits, APK, or quota tests.

## Combined WebView host checks

The original ae28eca browser fixtures reproduced all five combined failures
in 29 host tests. The budget and Reader-close fixtures now deliver a load
and matching WebView URL before the finish callback. The snapshot source
check follows the fenced navigation helper. The diet test checks real image
interception and the loopback exemption with zero native reloads. Corrected
fixtures and neighboring renderer, Eval and Handoff suites passed 96/96.
Production is unchanged. No phone, private site, or APK tested here.

## Composer UI, December 17

The editor now leads the card. Attach, preset, model with effort and Send
share a row. Stop replaces Send in place; a draft during streaming still
has both controls. Current state, usage and the working folder sit under
the card. Starter suggestions scroll in the space left by the editor and
keyboard instead of pushing controls off-screen. No picker-refresh logic,
provider requests, prompts or storage changed.

The same ComposerDockJiTTest class applied to 8563a7ef failed five of
eight checks: preset placement on phone, wide and narrow layouts,
the hidden model switch in landscape and the hidden folder with keyboard
insets. The candidate passed all eight, including attachment removal,
opening the selector and the Send/Stop transition. Focused Android host
suite: 43/43 across 14 classes. Python: 148/148.

The handoff includes before/after Android 35 Robolectric native graphics
captures from ChatScreen. Keyboard cases use a 42% IME inset, not a live
keyboard. The stream uses a local fixture. Phone, real IME and CI/hb remain
unverified. No installable APK was built.

## Checks-only CI, December 17

For Kaiser's no-APK round, six steps in Android Build now have `if: false`:
Build debug APK, Verify debug mock-provider policy and release exclusion,
Verify process service boundaries, Verify APK identity and signature,
Stage verified debug APK, and Upload debug APK. There is no automatic
restore. All six need an assembled APK or produce one.

The active checks retain unit tests, lint, Python, native library work,
release merge outputs and report upload. A new step verifies the debug
and release merged manifests and resource XML without app assembly.
Workflow parse and shell checks passed. The real merged-file checks
passed for both variants locally. Python passed 148/148 on the updated
workflow. The Android app and test tree is identical to the preceding
43/43 host-tested UI commit. No packaged-APK or signing checks ran.
Remote CI, lint and hb are still required on the final integration tip.

## Chess and browser test isolation, December 17

A vision model requesting a board on each move received ten images by
move ten: 729,540 bytes for the post-inspection request in the matched
loopback run. The new run sent one current frame, 86,021 bytes. Requests
before inspection carry zero images. The game preserves the move ledger,
not old pictures or signed reasoning chains. Active tool responses retain
their provider-required reasoning. Wrapped legal UCI works, but ambiguous
or illegal replies cannot advance the board.

A 120-second deadline spans the whole Black turn, including tool calls.
The request number shares the timer row. Cancel and timeout preserve the
position for Retry. Leaving the screen does not duplicate or cancel the
turn while the process survives. On reopen the durable board wins over
an older activity snapshot. API-default reasoning is optional for this
opponent only. No chat cap or arbitrary chess token ceiling was added.

Seven domain/restore checks and five turn checks failed on 81671827.
Host overlays passed 69 domain/adjacent checks and 49 chess UI checks;
those sets overlap. They do not prove provider speed, the cause of a
particular slow phone move, OS process survival or cache billing.

The composer CI rerun saw two paint fixture errors around replacement
of Dispatchers.Main. The fixture now drains attach and page jobs while
the dispatcher is live, then closes and joins teardown before reset.
The reader case requires a real first document and a second loading URL.
The original paint and scroll assertions stay. All three tests passed in
32 consecutive runs both before and after, so the CI race was not
reproduced locally. No browser production code changed.

## Remove the offline Credentials demo

Settings no longer has a Credentials row or page. The mock GitHub review, simulated responses and receipt code are gone, along with tests for those obsolete interactions. Account & providers and its real GitHub settings are unchanged. No access to keys, terminal commands or network permissions was added.

The old page ID is only a saved-state compatibility value. When an Android saved state names it, Settings displays the root list instead. It never renders a Credentials screen.

Production sweep: the explicit, installable Project overview pack remains in Plugins. Its review labels the example fictional and the installed pack reads real project data. The optional My AI source template keeps labelled starter replies inside the generated project, not Rivet's settings. The debug mock-provider network-policy check is not an end-user Settings feature. No second fake production settings surface was found.

Host Compose replay: the parent rendered the old copy both from the Settings row and after restoring the saved page; those two checks fail on the parent and pass on the candidate. The real Account & providers → GitHub route passes on both (candidate 3/3). The production source guard also fails on the parent. Python candidate checks: 148/148.

No device install, live credential/request, or APK check was performed. CI and hb must run after integration with the alarm repair.

## December 17 companion tester follow-up

[Launcher race, ownership states and plain-pair stage checks](docs/qa/dec17-browser-launch-and-labels.md).
The companion protects returning Go against automatic shutdown while Android
promotes the task, and shows that agent access is off on the live personal
surface as well as New tab. The observed `H test` banner is absent from the
source; a read-only source/pair check catches the old stage overlay before
the next authorized pair can leave Misty. This round produces no APK.

## Dec 17: alarm recovery across updates and background stops

The handset log showed an OS timer before the install and no Rivet timer afterward. It did not capture the saved ticket, job scheduler state, or delivery receipt. Both the old and current source already receive package replacement and reconcile on chat startup. The reproducible source gaps were that recovery abandoned the timer when the backup job could not be registered, and that a missed due ticket only got a normal job, not a timer. Recovery now restores each still-pending ticket from SQLite with the same identity and scope, even if the job is temporarily refused, and restores a missed timer on replacement or first chat launch. Cancelled and completed tickets do not return.

With special access, real alarms use Android's alarm-clock timer, falling back to its exact-while-idle timer if needed. The private exact callback starts a visible foreground service, without waiting for the chat database in the receiver. If Android refuses, the callback promotes the same persisted network job; with no exact access the approximate timer and backup job still work under Android's own rules. A foreground run and its backup share the existing atomic wake claim; neither repeats a claimed turn. The notification contains no note, provider or project text. The manifest checks allow only the private, explicit alarm runner and no additional permission.

The post-claim model request, prompt/preset assembly, and tool policies are unchanged. A wake adds only the existing alarm observation; the job and foreground runner do not each create a provider turn. Live cache and billing are not measured here. No APK was built. The two phones still need an install-over with a pending future alarm and an alarm that becomes due during install, plus an Android 16 Recents/Home run with and without exact access. A stopped app, restricted Samsung background policy, or offline network is not an on-time guarantee.

Platform references: [AlarmManager exact alarms](https://developer.android.com/develop/background-work/services/alarms), [foreground service background launches](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types).

## December 17 tester follow-up: same-chat and goal isolation

Selecting a folder from a fresh composer binds that draft first rather than
silently reopening the folder’s recent chat. Older chats keep their own
goals. A folder's legacy goal file is not adopted by a chat that did not
create it; reading the folder does not delete the file. Explicitly reopening
the original chat still shows its own history and Clear goal action.

A changed folder grant no longer leaves the existing chat stuck in a warning
loop. Reselecting the same granted folder can bind the new access after the
review. No send is replayed. Earlier history remains in the local transcript;
a new scope fence excludes retired-grant material from subsequent model calls.
An ordinary file edit does not change the grant or request prefix.

The folder replay failed on both prior tips and passed 4/4 focused Android
host checks on its lane. The healthy matched wire bodies were 23,072 and
23,149 bytes (est. 8,379 and 8,534 input tokens), equal to the parent after
normalizing the two runs’ existing clocks. The two goal tests independently
failed on the parent for opening the wrong chat and adopting an ownerless
legacy goal. The host candidate checks saw the same system/tool bytes, no old
objective, and no extra model requests. Provider billing and phone cache
ratios are not measured by these checks.

The compaction case is separate from the applied fixes. The real slash route
on the host fixture went from 704,914 to 52,485 estimated tokens on the first
try; the reported phone figures were 704,495 to 52,481. Both recall facts were
in the actual follow-up request without project memory. The tested forced
floor variant went to 60,307 estimated tokens and sent 23,406 more bytes
(181,114 vs. 157,708). No compact production change was made. The lower
boundary needs the owner’s decision before this case can be called accepted.

---

# Alarm + background-turn reliability overhaul — report

Branch: `fix/alarm-root-to-tip` in `.scratch/wt-alarm-root`, started from `a90aea8a`.
Scope: all turns (normal and alarm wakes), root-to-tip reliability per `hb-alarm-root-brief.md`.
Cache law: wake wire and turn prefix must stay byte-identical to normal turns.

## Status

| # | Defect | Commit | Parent-red test | CI |
|---|--------|--------|-----------------|----|
| 0 | Report skeleton | 915c0a81 | n/a | pending |
| 1 | Partial wake lock for active turns (normal + wake), guaranteed release | 0e431234 | `TurnWakeLockJiTTest` (green pass; parent-red log truncated by restart, re-check before delivery) | pending |
| 2 | `requestRetryDelay` Network branch always-null bug | 0b05618c | `NetworkRetryBranchJiTTest`: parent-red 1 failed, green passed | pending |
| 3 | FGS start failure detection | 5bb22bca | `UnhostedTurnJiTTest` + `TurnForegroundHostJiTTest`: parent-red 3 failed, green passed | pending |
| 4 | `onTimeout` correct signature for dataSync | 93c5809f | `PersistentProcessServiceTimeoutJiTTest`: parent-red timeout failure, green 1 passed | pending |
| 5 | Retry policy: extended bounded backoff + NetworkCallback, alarm turns, progressed pass-through | 8012d448 | `RetryPolicyJiTTest`, `PreDispatchRetryWaitJiTTest`, `AlarmDeliveryTest`, `PlanCacheJiTTest`: parent-red 4 of 7 failed; green 7 passed | pending |
| 6 | Process-death recovery tests (normal turns) + bounded successor re-arm on dead wakes | pending | pending | pending |
| 7 | Exact-alarm permission user-facing grant prompt at set time | pending | pending | pending |

## Platform findings

Sources were fetched and saved under `.scratch/alarm-root-research/` on 2026-12-21.

### Exact alarms and the Alarms & reminders access

- Apps targeting Android 12+ need the `SCHEDULE_EXACT_ALARM` special access to set exact
  alarms. The permission is declared in `app/src/main/AndroidManifest.xml`. Fresh installs
  targeting Android 13+ are not pre-granted `SCHEDULE_EXACT_ALARM`; a backup/restore to
  Android 14 also denies it. `canScheduleExactAlarms()` must be checked before scheduling.
  If revoked, the app stops and all future exact alarms are canceled; the system sends
  `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` when it is granted, and the app
  should check access again and reschedule.
  Source: <https://developer.android.com/develop/background-work/services/alarms>
  (saved: `developer.android.com_develop_background-work_services_alarms.txt`).
- To ask the user, explain why, then launch an intent with
  `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM` and a package URI. Source: same guide.
- `setExactAndAllowWhileIdle()` fires even in Doze; `setAlarmClock()` is never adjusted by
  low-power modes and exits Doze shortly before firing; `setAndAllowWhileIdle()` is
  inexact. Exact alarms are not affected by foreground-service background-start
  restrictions. Source: same guide.
- **Rivet today:** `AndroidAlarmScheduler.canScheduleExact()` (`alarm/AndroidAlarmScheduler.kt`)
  checks `canScheduleExactAlarms()`; `register()` falls back to
  `setAndAllowWhileIdle()` and returns `AlarmSignal.Inexact` when exact access is missing.
  `AlarmSettingsDetail` (`ui/provider/AlarmSettings.kt`) has an "Open Alarms & reminders"
  button but only inside Settings. At alarm-set time the model receives
  `alarmTimingAdvice()` text; the user sees no grant prompt. `ModelAlarmReceiver` handles
  `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` and reconciles.

### Foreground services, service types, timeouts

- Android 14+ requires each FGS to declare its type. `Rivet` declares `specialUse` on
  `AlarmWakeService` and `specialUse|dataSync` on `PersistentProcessService`, with the two
  `FOREGROUND_SERVICE_*` permissions and the `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property.
  Play requires FGS type declarations and `specialUse` subtype review.
  Sources:
  <https://developer.android.com/develop/background-work/services/fgs/service-types> and
  <https://support.google.com/googleplay/android-developer/answer/13392821>
  (saved `.txt` copies in `.scratch/alarm-root-research/`).
- Android 15 caps `dataSync` (and `mediaProcessing`) FGS time at 6 hours per rolling 24-hour
  window across the app, reset when the user brings the app to the foreground. When it
  expires, the system calls `Service.onTimeout(int startId, int fgsType)` (API 35); the
  service is no longer foreground and has a few seconds to stop itself or the system throws
  `RemoteServiceException`. `Service.onTimeout(int startId)` (API 34) is the
  `shortService` callback; on API 35 it is also called for `shortService`, not for
  `dataSync`. Source: <https://developer.android.com/develop/background-work/services/fgs/timeout>
  and <https://developer.android.com/reference/android/app/Service> (saved:
  `develop_background-work_services_fgs_timeout.txt`, `service.txt` / the reference HTML).
- Starting an FGS from the background is blocked on Android 12+ unless an exemption
  applies; one exemption is an exact alarm completing a user-requested action. A
  `BOOT_COMPLETED` receiver may start an FGS, but Android 15 forbids launching
  `dataSync` from `BOOT_COMPLETED` (throws `ForegroundServiceStartNotAllowedException`).
  Source: <https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start>
  and <https://developer.android.com/about/versions/15/behavior-changes-15>.
- An FGS keeps process priority but does not hold the CPU awake. A `PARTIAL_WAKE_LOCK` is
  needed when the screen is off. Doze, however, suspends network access and ignores wake
  locks; `setAlarmClock()` exits Doze shortly before the alarm, then Doze resumes if the
  device is left alone. So a wake lock covers screen-off CPU sleep, not Doze's network
  suspension; battery-exemption status matters for long unattended network turns.
  Source: <https://developer.android.com/training/monitoring-device-state/doze-standby>
  (saved: `training_monitoring-device-state_doze-standby.txt`).
- `android:stopWithTask` defaults to `false`, so removing the task does not automatically
  stop a started service on AOSP; `Service.onTaskRemoved()` is the callback if cleanup is
  wanted. Source: <https://developer.android.com/reference/android/app/Service> and
  <https://developer.android.com/guide/components/activities/process-lifecycle>.
- Samsung One UI battery management (Sleeping apps / Deep sleeping apps) can stop
  background work independently of AOSP; this needs a device check, not an assertion from
  docs. Source:
  <https://www.samsung.com/us/support/answer/ANS10003442/> (saved screenshot-derived text).

### Process death, boot, network mid-turn

- `ModelAlarmReceiver` handles `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`,
  `TIMEZONE_CHANGED`, `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`; `reconcile()` re-arms
  pending tickets and persisted `JobScheduler` jobs survive reboot. `AlarmStore.claim()`
  records the claim durably; `AlarmStore.claim`/`reconcile` move a `Claimed` row whose
  process is gone to `Unknown` with `stop=process-closed` instead of replaying it.
  Successful tool receipts are journaled in `TurnCheckpoint`/`RunJournal` and replayed
  as already-completed, never re-dispatched.
- Network death mid-turn: Doze suspends network; a backgrounded process under screen-off
  can also lose the radio/socket. Pre-dispatch failures can be retried; an ambiguous
  possibly-charged POST (request sent, no response) must stay a named stop with Resume, no
  blind resend. Progressed mid-stream failures pass through as `Network`/`Timeout` for
  AgentLoop policy.

## Audit map (current chain -> platform rule -> silent break)

| Link | Current mechanism (a90aea8a) | Platform rule | Silent break |
|------|------------------------------|---------------|--------------|
| Normal turn host | `ChatViewModel.startTurnNow` (`ChatViewModel.kt:3584`) calls `runtimeController.startTurn` (`3709-3714`) -> `ManagedProcesses.startTurn` (`ManagedProcesses.kt:406-434`) starts `PersistentProcessService` (`ACTION_START`, `dataSync` when only turns are active, `PersistentProcessService.kt:118-124`) | Android 12+ background-start rules; Android 15 `dataSync` 6h cap with `onTimeout(int,int)`; FGS does not keep CPU awake | `startTurn` catches start failure and logs only (`ManagedProcesses.kt:419-432`); turn runs unhosted. No wake lock. `onTimeout(startId)` is the wrong callback for `dataSync`. |
| Alarm wake host | `ChatViewModel.startTurnNow` passes `context=null` for alarms (`3709`), so no `PersistentProcessService`; `AlarmWakeService` (`specialUse` FGS, `AlarmWakeService.kt:37-41`) hosts `runAlarm` | `specialUse` FGS is legal for a user-visible alarm run; exact-alarm broadcast exempts the FGS start; BOOT_COMPLETED cannot launch `dataSync` | No wake lock; `startForeground` failure caught and only leaves the persisted job (`AlarmWakeService.kt:42-46`); no check that the turn is hosted. |
| Coroutine scope | `launchRun` uses `runRegistry.scope` (`SessionRunRegistry.kt:26`, `ChatViewModel.kt:3480`) | ViewModel clearing on task removal does not cancel app-level scope | Process death still kills it; no recovery surface on reopen except `restoreWakeFailure` for wakes. |
| Exact permission | `AndroidAlarmScheduler.register` falls back to inexact (`AndroidAlarmScheduler.kt:114-119`); `AlarmSettingsDetail` button only in Settings | Must check `canScheduleExactAlarms()`; surface + `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` | User never told at set time; silent inexact downgrade. |
| Retry | `ProviderError.requestRetryDelay` (`ProviderError.kt:108-123`): `Network -> if (connect/dns) null else return null` always returns null; 5 retries, 500ms..10s; `allowRequestRetry = alarm == null` (`ChatViewModel.kt:4521`) | Pre-dispatch DNS/connect/offline retry with bounded backoff + NetworkCallback; ambiguous POST loss stays stop+Resume; progressed mid-stream passes through | Alarm turns never retry; normal turns never retry Network at all; no connectivity wait. |
| Process death / successor | `AlarmStore.claim`/`reconcile` mark `Unknown`; `promoteSuccessor` only runs on `Completed` + reply (`AlarmStore.kt:271-282, 369`) | Durable wake recovery must never repeat tool side effects; dead wake must re-arm bounded successor | Dead wake leaves `Unknown` with no automatic successor retry. |
| Wake wire/prompt | `ChatViewModel` builds `alarmTool` and `alarm.event()`; `AgentLoop` gets same tools; wake adds only `ALARM_CONTEXT` observation | Cache law: byte-identical tools array; no wake-specific tool restriction | Guarded by existing wire tests; must remain untouched. |

## Fix list (verified defects, implementation order)

1. **Partial wake lock for active turns (normal + wake), guaranteed release.**
   Hold `PowerManager.PARTIAL_WAKE_LOCK` for the duration of any active turn, acquired when
   the turn starts and released in `finally` plus service teardown; cover both
   `PersistentProcessService` and `AlarmWakeService`, with a shared RAII-style holder.
2. **`requestRetryDelay` Network branch always-null bug.**
   Restore `connect`/`dns` retry after checking git history (`b533c2b2` originally returned
   null for all Network; a later branch change made only non-connect/dns null). Then extend
   per defect 5.
3. **FGS start failure detection.**
   Verify the FGS actually reached foreground for a turn; surface failure as a named stop or
   visible degraded state, never silently run unhosted. Check both `startForegroundService`
   failure and `startForeground` failure inside the service.
4. **`onTimeout` correct signature for `dataSync`.**
   Override `onTimeout(startId: Int, fgsType: Int)` (API 35) in
   `PersistentProcessService` (keep `onTimeout(startId)` for shortService parity if
   needed); on timeout pause/stop cleanly per `AgentRunControl`.
5. **Retry policy.**
   Extended bounded backoff + `NetworkCallback` reconnect listening for pre-dispatch
   failures (DNS/connect/offline between agent steps) for all turns including alarm turns;
   remove `allowRequestRetry = alarm == null` for the retry path; possibly-charged POST loss
   (sent, no response) stays named stop + Resume (no blind resend);
   mid-stream failures after progress pass through as `Network`/`Timeout` for AgentLoop
   policy; mayHaveRun-without-progress keeps `IncompleteGeneration` (adjust only the
   progressed path in `ChatGptPlanClient`).
6. **Process-death recovery tests + bounded successor re-arm on dead wakes.**
   Prove normal-turn mid-turn process death recovers with zero repeated tool side effects;
   irrecoverably dead wake re-arms a bounded successor retry alarm with plain retry
   wording in the bubble.
7. **Exact-alarm permission user-facing grant prompt at set time.**
   At alarm-set time, missing/revoked exact permission surfaces plainly with a one-tap
   grant path; never a silent inexact downgrade.

## Delivery log

- Report skeleton commit: `915c0a81`.
- Fix 1 wake lock: `0e431234`; green targeted test passed. Parent-red log
  (`.scratch/alarm-root-fix1-parent-red.log`) was cut off during compile by a runtime restart;
  re-verified before delivery below.
- Fix 2 network retry branch: `0b05618c`; parent-red failed
  `NetworkRetryBranchJiTTest.androidUnreachableConnectFailuresAreClassifiedAndRetried`,
  green passed.
- Fix 3 foreground host failure: `5bb22bca`; parent-red failed all three tests in
  `UnhostedTurnJiTTest` / `TurnForegroundHostJiTTest`, green passed.
- Fix 4 dataSync timeout signature: `93c5809f`; parent-red failed
  `PersistentProcessServiceTimeoutJiTTest.dataSyncTimeoutPausesTheRunAndStopsTheService`
  (2s timeout waiting for `SystemTimeout` pause), green passed.
- Fix 5 retry policy: `8012d448`; parent-red (production files from `93c5809f` checked out
  in-worktree) failed `RetryPolicyJiTTest.preDispatchNetworkFailuresGetExtendedBoundedBackoff`,
  `PreDispatchRetryWaitJiTTest.offlinePreDispatchFailureWaitsForValidatedNetworkBeforeRetrying`,
  `AlarmDeliveryTest.wakeRetriesPreDispatchNetworkFailureBeforeAnyProviderRequest`, and
  `PlanCacheJiTTest.brokenPlanConnectionAfterOutputKeepsTransportErrorAndDoesNotResend`
  (7 tests, 4 failed). Green passed all 7 targeted tests. Bounds: pre-dispatch `dns`/`connect`
  retry up to 8 times with 500ms→30s capped exponential backoff (~90s) plus up to 120s of
  reconnect waiting per turn; other retryable errors keep 5 retries/10s; ambiguous POST
  loss and timeouts never retry.
- Branch CI and final HEAD: pending.

## Device-check procedures for the tester round

These are device checks, not claims. Each needs the named build installed over the
previous build; no uninstall. Record Android version, One UI version, battery mode and
whether the screen was off.

1. **Swipe-out alarm (headline).** Set an alarm 2-3 minutes ahead in a chat with a model
   and a tool the reply needs (e.g. "check the time and answer"). Confirm the alarm bubble
   shows the landing time and exact note. Lock the screen, swipe Rivet from Recents, leave
   the phone asleep. Expected: alarm fires at the target time, wake turn finishes with a
   visible reply in the chat, no Resume tap. Also run once unlocked with screen off.
2. **Swipe-out normal turn.** Start a long normal turn (a multi-step prompt or a slow
   command), confirm the persistent notification appears, swipe Rivet from Recents, lock
   the phone and return after 5+ minutes. Expected: the reply is saved in the chat, not
   "Connection lost". Repeat while switching the screen off immediately.
3. **Airplane-mode toggle mid-turn.** Start a turn and a wake turn (alarm due in 1 min with
   the screen off); after the first request or tool call, enable airplane mode for 20-45
   seconds, then disable it. Expected: the turn waits/retries inside the same turn with
   bounded backoff and finishes; if the request may have reached the provider, the stop
   is named with "may have received this request / didn't resend" and Resume, never a
   blind resend. After the retry bound the alarm lands as a named stop plus an automatic
   retry alarm around 1 minute later whose bubble says "Alarm retry" and
   "Retry of an earlier alarm."; at most two automatic retries.
4. **Mid-turn process death (`adb shell am kill com.kaiser.rivet` or Recents swipe during
   a long wake turn).** While a wake turn is running a tool with a visible side effect
   (e.g. creating a note or running a command), kill the process from adb or swipe it
   away. Reopen Rivet. Expected: completed tool work is not repeated, a Resume banner
   names the stop, and an automatic retry alarm is armed (bounded). Tap Resume once and
   confirm the turn completes with no repeated side effect. Do the same for a normal
   turn: reopen, Retry/Resume, confirm no repeated write/command.
5. **Swipe-out + successor chain.** Set an alarm whose wake schedules the next alarm
   (e.g. "remind me again in 10 minutes"). Swipe out and kill Rivet during the first wake
   after it saved the next alarm. Expected: the staged next alarm still fires at its time,
   the earlier wake shows its recovery/Resume, and the chain does not silently die.
6. **Reboot re-arm.** With pending alarms, reboot the phone without opening Rivet. Expected:
   alarms fire on time and wake turns complete; the retry/backoff state survives reboot
   (reconcile refreshes the armed job/timer).
7. **Exact-alarm permission prompt.** Fresh install or revoke Alarms & reminders for Rivet
   (Settings > Apps > Rivet > Alarms & reminders OFF). Ask the model to set an alarm.
   Expected: chat shows plainly "Exact alarms aren't allowed. Android may run this alarm
   late." with a one-tap "Allow exact alarms" button that opens Android's Alarms &
   reminders screen; grant it, return, banner disappears. Repeat with permission granted:
   no prompt and the alarm is exact. Never an unexplained late alarm.
8. **Samsung battery settings.** Repeat test 1 with sleepy/deep sleeping apps and battery
   optimization default; record whether Samsung kills the wake host or delays it. If a
   wake started and the process died with no completion, confirm the app surfaces the
   plain guidance and does not nag in a loop.

## Not verified

- Nothing in this skeleton is a completion claim. Device-only behavior (recents swipe,
  Doze, Samsung battery killer, real radio teardown) is explicitly left for the device
  checks above.

# Restore Rivet Browser agent driving · 25 December 2026

Branch `fix/companion-browser-restore`, base `04f97844`. Not merged; no APK built;
versionName/versionCode and the self-updater untouched.

## What changed

### Companion (`rivet-browser`)
- **Wire.** `IRivetBrowser.command(channelHi, channelLo, sequence, op, argsJson)` (id 2)
  and `IBrowserClientEvents.reply(channelHi, channelLo, sequence, ok, code, body)` (id 2)
  are appended to the existing signer-locked AIDL. `BrowserWire` keeps `VERSION = 1` and
  `STATUS_ONLY = 1`, adds `DRIVING = 2` and `FEATURES = 3`, accepts `features in
  {STATUS_ONLY, FEATURES}` for version 1, and raises parcel caps to
  `MAX_COMMAND_BYTES = 128 KiB`, `MAX_REPLY_BYTES = 768 KiB`. Commands are per-channel
  monotonic; the peer UID is re-checked on every call; binder death and unbind detach and
  return control to the user after the input drain.
- **Bridge endpoint.** `BrowserBridgeService` routes `connect`/`status`/`command`, checks
  the signer pair and version/features, binds channels to a `CompanionAgentDriver`, rejects
  stale channel/sequence replays, pushes `state` updates, and caps replies
  (`browser_too_large` instead of a truncated payload).
- **Control and engine.** `BrowserProcess` no longer builds a status-only `BrowserControl`;
  agent mode shows the existing Take control / Hand browser to Rivet / Stop work controls.
  Take control revokes the agent lease immediately and answers `browser_user_driving`; hand
  back mints a fresh lease on the current public page; Stop work and `close` end the task
  cleanly (`close` is lease-gated); private/non-HTTPS pages stay personal and answer
  `browser_private_tab`. `ManualBrowser` tracks agent navigation, back, load wait/cancel,
  title/address, and keeps `handBack` on the live public view. `GeckoBrowserEngine` and
  `GeckoBrowserDelegates` allow agent navigation and load tracking while the agent owns
  control. Page read/inspect/act/eval run through the bundled `rivet_agent` WebExtension
  (`scripting` permission added; MAIN-world eval calls `browser.scripting.executeScript`
  with a function, isolated eval uses `browser.tabs.executeScript`); screenshots use
  `GeckoDisplay.capturePixels`. Close/open never clear cookies or storage; `clear_storage`
  stays behind the existing approval path. URLs and tokens never go into logs or intents.
- **Copy.** "Hand back to Rivet" → "Hand browser to Rivet"; agent-capable builds no longer
  show "Agent access is off" while the agent can drive.

### Main app (`:app`)
- **Tool surface.** Selecting Rivet Browser advertises the same `BrowserTools.definitions`
  (names, descriptions and parameter schemas unchanged) on normal turns, workers,
  wake/alarm turns and the idle context request. Built-in execution is unchanged;
  companion calls route through `CompanionBrowserRunner`, keeping `BrowserUrlPolicy`
  normalisation, cleartext refusal, approval requests, sensitive-field refusal,
  `browser_user_driving` handoff, `browser_private_tab`, and `browser_upload_unavailable`.
- **Persistent driving link.** `CompanionDrivingLink` keeps one driving channel per app
  process, serialises connects, correlates replies by sequence, falls back to a status-only
  probe for older companions, and fires a best-effort `cancel` when a tool coroutine is
  cancelled. Link failures are explicit: `MISSING`, `MISMATCH`, `OFFLINE`, `OLD`, `PRIVATE`,
  `PAUSED`, `ANDROID`; each names the cause on the tool call and in the state line.
- **Router.** `enterForSelectedBackend` lets companion tool calls hold active-work slots
  without opening the built-in WebView; built-in `enter` keeps its original guard. Selection
  copy is "Rivet Browser selected. Agent tools drive it."
- **State line.** `RuntimeSnapshot` reports
  `Browser: Rivet Browser on; <who is driving>; page <scheme://host[:port]/path≤80>` when
  reachable, and `Browser: Rivet Browser selected but unavailable: <reason>` when not. Never
  `Browser: unknown`; never `Browser: agent off` for a selected companion. The page label is
  scheme/host/port/path only (no query, fragment or tokens).
- **Settings copy.** Companion detail is "Agent tools drive Rivet Browser. You can take
  control in the app."; `BrowserLink.READY` says "Rivet Browser replied and can take agent
  tasks."; `browser_manual_only` no longer claims only the user may open the browser.

## Tests and parent-red proof

- Companion module `:app:testDebugUnitTest` (`rivet-browser`): **189 tests, 0 failures,
  0 errors, 0 skipped** (final state; Gradle `BUILD SUCCESSFUL`, 6s up-to-date after the
  last full 3m21s run).
- Root app targeted Robolectric suites: `BrowserCompanionRunJiTTest` (4),
  `BrowserStateTruthJiTTest` (2), `BrowserBackendDispatchTest` (5),
  `BrowserSettingsJiTTest` (3) — **14 tests, 0 failures, 0 errors, 0 skipped**;
  `BUILD SUCCESSFUL in 15m 11s` on the final source state.
- **Parent-red on `04f97844`:**
  - `BrowserCompanionRunJiTTest.absentCompanionStillAdvertisesBrowserTools` and
    `companionToolCallNamesTheMissingAppAndNeverOpensWebView`: parent
    `ChatViewModel` advertises `BrowserTools.definitions` only when `builtIn` is true
    (parent lines 2328–2329 and 3672–3673), so a companion selection sends zero browser
    tools and a scripted `browser_status` call yields `browser_manual_only`, not
    `browser_companion_missing`. Both assertions fail on parent.
  - `BrowserStateTruthJiTTest.companionSelectionAdvertisesSameToolsAndNamesTheMissingApp`:
    parent advertises zero browser tools and maps `BrowserBackend.COMPANION` to
    `CompanionManualOnly` → `"Browser: agent off"` (parent `ChatViewModel:4181`). The tool
    list, `"Rivet Browser selected but unavailable"` and `"Install the matching Rivet
    Browser app first."` assertions all fail on parent.
  - `BrowserBackendDispatchTest.companionToolsNameTheMissingAppWithoutStartingWebViewOrPreview`:
    parent `BrowserTools.prepare` calls `backend.enter(ticket)`, which throws
    `browser_backend_changed` for a non-built-in ticket, so the result never contains
    `browser_companion_missing`. The old test asserted that refusal; the new assertion fails
    on parent.
  - `BrowserSettingsJiTTest` (all 3 walks): parent renders "Only you can browse and sign in
    here."; the assertion on "Agent tools drive Rivet Browser. You can take control in the
    app." fails on parent.
  - Companion JiTTests (`BrowserWireTest`, `BrowserBinderTest`, `CompanionAgentDriveJiTTest`,
    `CompanionHJiTTest`, `BrowserChromeTest`) exercise the new wire constants, bridge
    command/reply transactions, `CompanionAgentDriver` and control states added on this
    branch; those symbols are absent on `04f97844`, so they cannot compile/pass there.
  - Parent runs were not repeated during this final pass; the red is established from the
    parent source lines above and from the test diffs.

## Cache / prompt delta

- **Tool schemas: unchanged.** `BrowserTools.definitions` still has the same 19
  `browser_*` tools with identical names, descriptions and parameter schemas; built-in
  selection delta is 0 bytes. `PromptComposition` folds guidance into the description
  identically for both backends.
- **Companion selection: gains the same browser tool block as built-in.** Parent advertised
  zero browser tools for companion; branch advertises the same 19-tool block as built-in, so
  the companion prefix now matches the built-in prefix and stays byte-stable across backend
  switches. This is the intended cost of restoring the tools; no per-backend schema variant
  was added.
- **State line:** parent companion line was `Browser: agent off`. Branch:
  - missing/unreachable:
    `Browser: Rivet Browser selected but unavailable: Install the matching Rivet Browser app first.`
    (+76 chars over `agent off` for the missing-app case),
  - reachable idle: `Browser: Rivet Browser on; agent tools available` (+30 chars),
  - driving with page: `Browser: Rivet Browser on; agent driving; page https://host/path`
    (+49 chars plus path, max 80 chars).
  The change lands in the per-turn runtime snapshot internal context, not in the stable tool
  prefix.
- No new messages, no extra provider calls, no cache-key change. Live cache-hit/billing was
  not measured.

## What only a real phone can prove

- Real cross-app IPC between the Rivet main app and the signed Rivet Browser companion
  (signer-locked binding, binder death/unbind, AIDL parcel limits on device).
- Real GeckoView rendering, `GeckoDisplay.capturePixels` screenshots, and the `rivet_agent`
  WebExtension's MAIN-world `scripting.executeScript` and isolated `tabs.executeScript`
  paths on the installed GeckoView AAR.
- Google sign-in staying signed in inside the companion across agent navigation and Take
  control / Hand browser to Rivet / Stop work.
- End-to-end walk: select Rivet Browser → ask the model to open a page → model drives the
  companion → Take control mid-task (agent stops instantly) → Hand browser to Rivet (agent
  resumes) → Stop work (clean end); switch back to built-in; close/reopen the app; companion
  not installed.
- Visual check of the companion control band in agent mode and the updated Settings copy.
- Actual prompt-cache hit rate/cost on a provider route.

## Not verified

- No device/emulator run, no APK built, no merge.
- Root full test suite not run; only the four targeted suites above (each root compile/test
  run takes ~13–14 min).
- No live provider request, cache measurement or billing check.
- Companion visual QA beyond Robolectric layout tests was not done.


---

## Perf pass — companion page snapshot cache

Base: 632b0ae9. Branch: `perf/companion-read-cache`.

The companion had no reader cache: every `browser_read`/`browser_find` asked Gecko for a
full DOM snapshot, shipped the HTML and ran Jsoup again. The runner now keeps one page
snapshot and its extracted documents keyed by a revision token/version/URL from a small
page-side watcher (MutationObserver plus input/change/resize/style readiness). The
snapshot is dropped on open, back, close, reset, click, type, key and eval, and if the
watcher cannot be installed the cache is not used.

Evidence (GitHub Actions harness): five repeated reads now cause one snapshot fetch and
one extraction, both `visible_only` variants share the raw snapshot, and a version, URL
or token change forces a fresh fetch. Existing `BrowserCompanionRunJiTTest` passes. Full
Android Build 51887523484 passed.

Not verified: live companion device runs, SPA DOM mutations that do not emit a mutation
or those events, and CSS-only changes not caught by the shape/watch signals. This is the
highest-risk branch: any missed change would serve a stale page.

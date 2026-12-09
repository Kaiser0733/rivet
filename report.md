# Message history and long-session lag

Branch: `fix/msg-vanish-lag`. Parent: `0bc4de7bf04f4b55f842c062e36febfacdaaba0a` (Rivet 2.1.3 / 42).

## Changes

- **V1 — Keep sent prompts visible and older history reachable.** The live window still holds at most 100 events, including the newest accepted human prompt even after more than 100 assistant/tool events. A synthetic goal-round prompt cannot replace it. A mid-run send still goes through the durable composer inbox, then gets pinned when it starts its own turn. SQLite cursor pages load older rows without dumping the transcript into memory. A historical page stays put during a live turn; Newer messages and Latest messages return to the live view. A matching tool receipt just beyond a page boundary can finish the card without consuming a display slot or moving the cursor.
- **V2 — Trim proven summarized rows only.** The replay boundary no longer authorizes raw transcript deletion. The store marks only older assistant/tool rows it can uniquely match to a prefix covered by a new summary. All sent user rows, the current turn, and the retained suffix stay. A prune-only fallback or an old checkpoint without coverage proof does not authorize trimming. The database migration defaults existing rows to unmarked.
- **L1 — Bound live answer layout.** Streaming keeps sealed pages and updates a live tail of at most 2,048 characters. Earlier text stays scrollable; the full answer stays in state. A retry, width change, or a correction to already-shown syntax can rebuild affected pages. The incremental display keeps the sanitizer output and switches to the existing Markdown renderer when the answer completes. The provider still publishes its existing full string snapshots; this change does not claim that work is gone.
- **L3 — Reuse unchanged activity rows.** The cache follows the visible session window, drops evicted rows, and refreshes the affected batch when a receipt, lifecycle stage, or worker detail changes. Ordering still takes a light pass over the visible rows.

## Parent failures

Ran the source-compatible test changes on the untouched production code at `0bc4de7b`, using the app's Gradle/Robolectric test task. Seven cases ran: five failed on the specific bugs below; the two text-parity controls passed unchanged.

| Fix | Test | Observed on the parent |
| --- | --- | --- |
| V1 | `ChatViewModelTest.midRunUserMessageStillExistsAfterAHundredEventTurnAndReopen` | After 55 real tool receipts, the accepted mid-run prompt fell out of the live transcript. |
| V2 | `CodingSessionsTest.compactionDropsRawEventsBeyondThePerSessionBudget` | Reopen returned zero visible rows instead of the expected three; the existing event-count assertion alone did not catch the loss. |
| V2 | `ChatViewModelTest.manualCompactionUnderStoragePressureKeepsSentMessagesAfterReopen` | The manual compaction flow returned none of ten sent user messages on reopen. |
| L1 | `LiveAnswerLayoutTest.theLiveTailIsBoundedAndTheReaderCanScrollBackToTheFirstWord` | One live `Text` received 16,029 characters, exceeding the 2,048-character bound. |
| L3 | `TranscriptActivityUpdateTest.arrivingAnswerDoesNotReadAnEarlierToolsReceiptAgain` | A new answer reread one completed tool receipt instead of zero. |

## Focused evidence

- **V1:** The JVM projection check went from 0/2 on the old clipping expressions to 2/2 on the fix. A separate check of the production page reader against SQLite walked all 356 visible rows in order with 160 hidden rows, then walked forward. A 201-event fixture verified a matching tool receipt at the exact page boundary. These are checks in addition to the Gradle cases, not added to the app suite total.
- **V2:** The same 12 storage cases using real SQLite through a JVM adapter went from 5/12 to 12/12. In the 2,003-row case, the parent kept zero raw rows; the fix kept 2,002, deleting only the summarized old answer. The cap is not a reason to delete protected or unproved rows.
- **L1:** The two new output-parity checks passed on parent and fix. Standalone checks passed 19/19 on the fix. An extra seeded comparison matched all 284,958 publication prefixes against the old sanitizer. A long-line check measured no additional sealed pages for a 10-character append and verified that the full text was still present.
- **L3:** Focused projection checks passed 20/20. A comparison against the literal parent projection matched all 31,287 indexed items over 2,200 mutations. In a separate 300-event rolling-window fixture, receipt inspections dropped from 12,400 to 150 with unchanged output. Those numbers count work in a fixture, not frames on a phone.

## Branch test totals

- App `:app:testDebugUnitTest`: **2,215 passed, one failed, zero skipped** out of **2,216**. All five parent-red tests above passed, as did both text-parity controls. The combined branch also passed the goal-refire/Stop/provider-error walk, Compose history-scroll check, SQLite page-seam check, and the focused answer layout tests.
- The one failure was `ProviderEditorRequestsTest.signInChatGptPlanUsesEditorIdAndSkipsPersistWhenModelFetchFails`: `TimeoutCancellationException: Timed out waiting for 5000 ms`. The isolated test failed the same way on the branch and on the clean, unmodified parent. This task remains red; it was not skipped or changed.
- Terminal `:terminal-emulator:testDebugUnitTest`: **2 passed**, zero failed or skipped. The native Linux command-owner-death check passed too.
- Python `python3 -m unittest discover -s scripts -p 'test_*.py'`: **106 passed**. Three source guards were updated to check the new paths. `git diff --check` passed.

The Gradle runs used 8.13, JDK 21, Android SDK 35, and Robolectric. The four workstreams were implemented by separate GPT-6.2 Astra subagents at max reasoning and then reviewed together.

## Code commits

- `f3d16cd7168852058d9bf1cd1e803fa996cd116b` Keep the latest composer prompt in view and page through older chat events.
- `5bf1aefad7740915d40949b495199ae1b06912a9` Exercise history through a goal refire, Stop and provider failure.
- `2aeb046575b46dc9e10cdfb870aaa469d0d36914` Use the same visible rows for live clipping and history cursors.
- `d12ae80fa6267b1abf13db2e7282e6e4af568a37` Trim only transcript rows covered by the checkpoint.
- `d43ebcfac6e5f83d1415692a64e7795dba0db85d` Lay out the live answer in bounded, scrollable pages.
- `6ef43acae81a88c7d2ca5cc5f5202f6cbe4b5870` Reuse unchanged activity rows within the visible transcript.
- `b5cc0f8177e090c9f9a519aa1f854da9a21a20e0` Keep a tool card correlated at a history page boundary.
- `eb65759d9dd042aa4c22e7046adaf6d8e1c0580f` Keep transcript guardrails aligned with the new paths.

## Limits

No physical device, original affected conversation database, instrumentation suite, frame-time trace, or real long-session walk was available. Verify touch scrolling, long mixed-script line wraps, text selection, and frame times on a low-RAM phone. This code cannot restore raw events already deleted by an older build. Expanded reasoning layout (L2), durability-path full-context copies (L4), the self-updater, and app version fields are unchanged. No APK, pull request, or merge.

[Previous fix-pack report](https://github.com/Kaiser0733/rivet/blob/0bc4de7bf04f4b55f842c062e36febfacdaaba0a/report.md).

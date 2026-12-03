# Rivet Round 12

Branch `fix/round12` from `9945a03e`. The root-cause trace and plan were committed first as `4b88d626`. [Plan](fixround12_plan.md)

## 31. Cold `run_command`

`RuntimeController` put a 45-second deadline around `shellWorktree`. The cold `WorkspaceMirror` opens every SAF file for the shell's worktree. `projectDeadline` cancelled that copy at the deadline, then the runtime returned `mirror_preparing` and `sync: not_started` before starting the process. Increasing the requested process time left the preparation deadline in place.

On the parent, a 5,100-file fixture with 10 ms per provider open hit the deadline at 45.093 s and 4,015 opens. The retry completed at 13.595 s. It opened 1,085 additional documents and reread the interrupted one. This demonstrates that the existing resume path can reuse a partial copy when the provider supplies usable size and modification stamps. The device's 167 s and 128 s observations are failed turn durations. The device's uninterrupted copy time and stamp coverage remain unknown.

`RuntimeController` now owns a shared cold preparation per project. A cancelled waiter leaves the task running. A later caller can join it, and a waiting command starts after the copy completes. `WorkspaceMirror` serializes the same worktree directory across mirror instances. `ProjectToolDeadline` delegates the managed command deadline to the runtime, which starts that deadline after the cold copy. The subprocess retains its requested limit. Commits `0f1b9d72`, `60838ee5`, `5c3ab230` and `803940cf`.

## 32. Browser Back

Round 11 decremented a saved cursor and called `loadUrl` for the previous URL. WebView treated that operation as a new navigation. Google could redirect that fresh request through pages the user was trying to leave. The Back path also called `ensureRenderer` and entered ordinary page-load paint recovery. `restartRenderer` was the sole writer of the device's restart banner. The report supplies no trace of which paint recovery branch scheduled that restart. [Android WebView API](https://developer.android.com/reference/android/webkit/WebView) and [WebViewClient API](https://developer.android.com/reference/android/webkit/WebViewClient)

`BrowserSession` now traverses the active renderer's native Back and Forward list. A history visit avoids page paint recovery and updates the persisted current URL from WebView callbacks. At the root or without a live renderer, Back returns the existing signal to close the overlay into chat. Tab switches that reuse a WebView clear the outgoing tab's native history when the incoming page finishes. JSON snapshots still restore each project's active tab and last URL. A released renderer's former history is discarded. Commits `448975f7`, `5c3ab230` and `d4376410`.

## Verification

| Item | JiTTest | Result on `9945a03e` | Result on `fix/round12` |
| --- | --- | --- | --- |
| 31 | `WorkspaceMirrorTest.coldLargeCommandWaitsForOnePreparationAndRuns` | The command returned `mirror_preparing` before starting the process | One call reached the process, exited zero and opened all 5,100 documents once |
| 31 | `WorkspaceMirrorTest.cancellingACommandWaitKeepsTheProjectCopyForTheNextCaller` | After caller cancellation, waiting for the copy to reach a later document timed out | The copy kept progressing. The next caller ran the command after 20 total opens for 20 files |
| 32 | `BrowserProjectScopeTest.backTraversesNativeHistoryWithoutLoadingSavedUrls` | The native cursor stayed at index two after two Back presses | It reached index zero with no new URL loads. Forward also followed the native cursor |
| 32 | `BrowserProjectScopeTest.savedTabWithoutALiveRendererClosesAtTheRoot` | Back tried to obtain a renderer and returned `browser_renderer_blocked` | Back returned `browser_no_back` without requesting a renderer |
| 32 | `BrowserSessionReaderCloseTest.closingActiveTabInReaderModeUnparksAndDefersRestoreUntilSurvivingPageFinishes` | The reused renderer kept its outgoing history | The incoming tab cleared the old native history when its page finished |

The old synthetic-history assertions were replaced with tests for native navigation and decoding the last open page from legacy snapshots. The five focused JVM tests passed. The full local Kotlin/JUnit run passed 2,026 tests with zero failures and zero ignored. It used the cached Android dependencies and Robolectric runner. The Python checks passed all 105 tests.

## Device checks left open

- The shell fixture exercises the real SAF mirror and command admission with a fake process. The actual cold `run_command` and the start of a long-running command still need confirmation on the SM-A035F.
- The browser fixtures model native history and page callbacks. The recorded Google redirect and first Back on the handset still need verification.

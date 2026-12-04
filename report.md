# Browser loading and page focus

## Regression trace before the fix

The owner reports that Google and Wikipedia loaded on `244ee95d` (build `eba70cf0`). On `1c0708b2` (build `fef663d5`), Google and searches stopped loading. The only production changes in that range came from `099e1fc3` and affected `RivetApp.kt`, `BrowserScreen.kt`, and `BrowserHost.kt`.

On `1c0708b2`, `RivetApp.kt:138,487–495` collects the selected browser's state and mounts its screen. `BrowserScreen.kt:136–143` submits the address to that session and line 286 passes its session parameter directly to `BrowserHost`. On `244ee95d`, the app supplied the host slot at `RivetApp.kt:496–498` and read `chatViewModel.browser` from that slot. The getter returns the selected project session, which can change at `ChatViewModel.kt:313–324`.

`BrowserHost.kt:29–45` creates and attaches the WebView in the AndroidView factory. Compose UI 1.7.8 calls this factory once for a retained AndroidView. The host has a stable composition position and no session key. If the screen switches between sessions that both need a renderer, Compose keeps the existing AndroidView and the new session is never attached. `BrowserSession.kt:2847–2859` waits for its own attachment before `loadForInteraction` can call `loadUrl` at line 2870. The address-bar search reproduced this failure on both baselines. The root cause of the owner's Build B regression remains unconfirmed.

Build A's `BrowserHost.kt:38–47` passed a page touch and native focus gain to `BrowserScreen.kt:140`, which cleared the Compose owner's focus during the WebView handoff. Build B requests native focus on page down and returns the event to the WebView. The URL policy, network request path, WebView setup, and page callbacks are identical in both builds.

## Fix

`b14e6feb` records the failure path before the code change. `8032b22b` restores the app-supplied host slot in `RivetApp.kt:496` and `BrowserScreen.kt:287`, using Build A's placement with Build B's native focus handling. `BrowserHost.kt:32` keys the AndroidView to its session so a session change releases the old view with its original owner and attaches a new one. The page touch still requests native focus and returns `false`.

`BrowserUrlFieldUiTest.kt` exercises the Google start-page button and submits a search with the address field's Go action after a mounted screen changes sessions. `BrowserSourceSafetyTest.kt` checks the restored app wiring.

## Verification

| Robolectric check | Build A `244ee95d` | Build B `1c0708b2` | Fix `8032b22b` |
| --- | --- | --- | --- |
| Google start page, with a renderer attached | Pass | Pass | Pass |
| Search after changing sessions in a mounted screen | No WebView load request | No WebView load request | WebView received the Google search URL |
| Native focus survives page touch after address editing | Lost WebView focus | Pass | Pass |
| Page touch hands off focus without an explicit keyboard hide | WebView failed to gain focus | Pass | Pass |

The full browser package ran **265 tests across 71 classes, with zero failures**. Two additional project checks passed in `ChatViewModelTest`: `switchingProjectsDiscardsTheClosedBrowser` and `eachProjectKeepsItsOwnBrowserTabs`. The JUnit/Robolectric runner used cached build inputs, compiled the changed sources for each variant, and used IPv4 loopback. Local logs and the runner are in `.scratch/browser-dead/`.

## Honest gaps

The load assertions observe requests sent to a shadow WebView. The native-focus assertions observe Android view focus. Live page rendering, live Google and Wikipedia results, the cold-renderer path, and the system keyboard on the owner's phone remain unverified. A cold-renderer probe timed out on both baselines and did not distinguish the releases. The app hosting rollback is based on the reported Build A behavior. The local session handoff failure predates Build B, so it cannot establish what changed on the phone.

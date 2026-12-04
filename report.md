# Browser loading and page focus

## Regression trace before the fix

The owner reports that Google and Wikipedia loaded on `244ee95d` (build `eba70cf0`). On `1c0708b2` (build `fef663d5`), Google and searches stopped loading. The only production changes in that range came from `099e1fc3` and affected `RivetApp.kt`, `BrowserScreen.kt`, and `BrowserHost.kt`.

On `1c0708b2`, `RivetApp.kt:138,487–495` collects the selected browser's state and mounts its screen. `BrowserScreen.kt:136–143` submits the address to that session and line 286 passes its session parameter directly to `BrowserHost`. On `244ee95d`, the app supplied the host slot at `RivetApp.kt:496–498` and read `chatViewModel.browser` from that slot. The getter returns the selected project session, which can change at `ChatViewModel.kt:313–324`.

`BrowserHost.kt:29–45` creates and attaches the WebView in the AndroidView factory. Compose UI 1.7.8 calls this factory once for a retained AndroidView. The host has a stable composition position and no session key. If the screen switches between sessions that both need a renderer, Compose keeps the existing AndroidView and the new session is never attached. `BrowserSession.kt:2847–2859` waits for its own attachment before `loadForInteraction` can call `loadUrl` at line 2870. The address-bar search reproduced this failure on both baselines. The root cause of the owner's Build B regression remains unconfirmed.

Build A's `BrowserHost.kt:38–47` passed a page touch and native focus gain to `BrowserScreen.kt:140`, which cleared the Compose owner's focus during the WebView handoff. Build B requests native focus on page down and returns the event to the WebView. The URL policy, network request path, WebView setup, and page callbacks are identical in both builds.

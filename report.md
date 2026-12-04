# Root cause: page fields cannot raise the keyboard

Phase 1 report. No production code has been changed yet. The previous UA
report is in git history (`7f4a1388`).

Branch: `fix/browser-routing`, parent `7f4a1388`.

## The chain

The browser WebView is hosted by Compose in the MainActivity window, not in a
dialog or separate window:

- `RivetApp.kt:488-499` composes `BrowserScreen` full-screen over the chat.
- `BrowserScreen.kt:288-289` puts the host in a full-width `Box`.
- `BrowserHost.kt:33-47` creates one `WebView` in an `AndroidView` and
  attaches it to `BrowserSession` (`BrowserSession.kt:2007-2057`).
- `AndroidManifest.xml:42` already declares
  `windowSoftInputMode="adjustResize"`; there is no `FLAG_NOT_FOCUSABLE`
  window in this path. The keyboard failure is not a window-flag problem.

When a page is touched, `BrowserHost` invokes the interaction callback before
the WebView processes the touch (`BrowserHost.kt:38-41`), and again when the
WebView itself gains focus (`BrowserHost.kt:42-44`). `BrowserScreen` passes
`clearUrlFocus` as that callback (`BrowserScreen.kt:289`). `clearUrlFocus`
does two things (`BrowserScreen.kt:135-138`):

1. `focusManager.clearFocus()`
2. `keyboardController?.hide()`

The second call is the failure. Every tap into a web page runs
`keyboardController?.hide()` before the WebView can focus the page's input
field and establish its input connection. The WebView focus listener runs the
same callback again immediately after the WebView gains native focus. The
page DOM can still receive focus, but the IME has just been explicitly hidden
for the same window, so no soft keyboard appears.

`LocalSoftwareKeyboardController.hide()` is the Compose bridge to
`InputMethodManager.hideSoftInputFromWindow`, which dismisses the current IME
client for the window:
https://developer.android.com/reference/android/view/inputmethod/InputMethodManager#hideSoftInputFromWindow(android.os.IBinder,%20int)
The Android IME framework gives the currently focused view's input connection
to the IME; hiding the window's IME immediately before the WebView's editable
element asks for it is the exact failure. The WebView is focusable and does
hold the window; `BrowserSession` does not disable input or focus. The
only unconditional keyboard-hide in the page-touch path is this callback.

## Why it exists

Commit `150c5d47` added `onPageInteraction` for the URL field's select-all
re-arm. It reused the URL field's `clearUrlFocus` (clear focus **and** hide
the keyboard) for page touches as well. The intent was to close the URL
keyboard when touching the page; the side effect is that it also closes the
page field's keyboard.

## What is not the cause

- No `FLAG_NOT_FOCUSABLE` and no non-resizable/pan window mode.
- The host is not a dialog or a floating overlay; it is the activity's
  full-screen Compose `AndroidView`.
- The WebView is not non-focusable by configuration; it is attached on the
  main thread and receives the touch.
- `BrowserSession.kt:1332`'s `requestFocus()` is in the agent key-dispatch
  path (`key()`), not on a user tap into a page field.
- No other keyboard-hide is called on this path: the other hide is
  `BrowserScreen.kt:132` when the whole browser becomes invisible.

## Planned fix (not yet applied)

Split the URL-field hide callback from the page-interaction callback:
page interaction should clear Compose URL focus without calling
`keyboardController?.hide()`, leaving the WebView's own IME request intact.
The URL navigation/options and browser-close paths keep hiding their own
keyboard.

The test seam is the existing `BrowserUrlFieldUiTest` host-content hook: a
fake `LocalSoftwareKeyboardController` can observe whether the page-interaction
callback calls `hide()`. That is red on this parent and green after the split.
The real WebView/IME transition is device-only, so the report will keep that
as an honest gap.

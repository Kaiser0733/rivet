# Report: no keyboard inside Rivet's browser (improvement item 36)

Branch: `fix/browser-routing`, parent `7f4a1388` (the UA report commit).
Root-cause report commit (before any production change): `1faf007b`.
Fix commit: `6911a6d3` — `Clear the URL field without hiding the page IME`.

## Root cause (committed first)

The WebView is hosted full-screen in the MainActivity window by Compose:
`RivetApp.kt:488-499` -> `BrowserScreen.kt:290-291` -> `BrowserHost.kt:33-47`.
`AndroidManifest.xml:42` already has `adjustResize`, and there is no
`FLAG_NOT_FOCUSABLE` window in this path.

`BrowserHost.kt:38-44` invokes `onPageInteraction` on **every WebView
ACTION_DOWN** and again when the WebView gains focus. `BrowserScreen.kt:291`
passed the URL field's `clearUrlFocus` as that callback. `clearUrlFocus`
does two things (`BrowserScreen.kt:135-138`):

1. `focusManager.clearFocus()`
2. `keyboardController?.hide()`

Thus every tap into a page first explicitly hides the window's IME, before
the WebView processes the touch and focuses the page's input element. The
WebView focus listener invokes the same callback again after the WebView
gains focus. The page DOM can get focus, but the IME has just been dismissed
for the same window, so the page field never raises the keyboard.

`LocalSoftwareKeyboardController.hide()` is the Compose bridge to
`InputMethodManager.hideSoftInputFromWindow`, which dismisses the current IME
client for the window:
https://developer.android.com/reference/android/view/inputmethod/InputMethodManager#hideSoftInputFromWindow(android.os.IBinder,%20int)
The IME framework gives the focused view's input connection to the IME;
hiding the window's IME immediately before the WebView's page field asks for
it is the failure.

The callback was added by `150c5d47` for URL select-all re-arm; it reused the
URL field's hide-keyboard callback for page touches. `BrowserSession.kt:1332`
`requestFocus()` is agent key dispatch, not user page focus.

## Fix

`BrowserScreen.kt:139-140` adds `clearPageFocus`, which only clears Compose
URL focus. `BrowserScreen.kt:291` passes it to the host for page interaction.
The URL navigation/options/close paths still use `clearUrlFocus`, which
clears focus and hides the URL keyboard. No reader, routing, UA, session, or
window-flag behavior changed.

## JiTTest evidence

Parent production `7f4a1388`, with the new structural test added but before
the production change:

```
Tests run: 1, Failures: 1
pageTouchUsesTheClearOnlyCallback:
  page touches must not use the URL field's hide-keyboard callback:
  hostContent(Modifier.fillMaxSize(), clearUrlFocus)
```

After the fix:

```
OK (1 test)
```

Test: `BrowserPageKeyboardWiringTest.pageTouchUsesTheClearOnlyCallback`.
It is a structural wiring test: real WebView IME ownership is not executable
in a plain JVM test. A stronger Compose fake-keyboard test
(`BrowserUrlFieldUiTest.pageInteractionDoesNotHideThePageKeyboard`) was also
added and compiles, but could not be executed locally; see honest gaps.

## Local test results

- `:app:compileDebugUnitTestKotlin` completed successfully after the fix.
- Browser/reader suite actually run (custom JUnitCore against the compiled
  debug-unit-test classes): `OK (48 tests)`.
  Classes: `ReaderServiceTest`, `ReaderExtractorTest`, `ReaderCacheTest`,
  `ReaderBlocksTest`, `BrowserDesktopModeTest`, `BrowserUrlPolicyTest`,
  `BrowserSourceSafetyTest`, `BrowserPageKeyboardWiringTest`.
- `:app:testDebugUnitTest` could not run locally: offline dependency
  resolution for the Robolectric/Compose runtime classpath fails on
  uncached artifacts (e.g. `com.google.testparameterinjector:test-parameter-injector-parent`,
  `androidx.lifecycle:lifecycle-common-java8`, and
  `androidx.test.espresso:espresso-core`). No Gradle test report is claimed.

## Honest gaps

- The actual WebView/IME transition is device-only. The structural and
  fake-keyboard tests prove the callback no longer calls `hide()`; they do
  not prove a real WebView raises the soft keyboard. Device verification is
  required.
- The Compose `BrowserUrlFieldUiTest` fake-keyboard test was not executed
  locally; the local Robolectric/Compose runtime could not be assembled from
  the offline cache. It compiled successfully. CI has the real dependencies.
- I did not run an APK, device, or merge; none of the protected release
  fields or updater code was touched.

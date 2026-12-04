# Browser page keyboard

## Root cause on `244ee95d`

The owner's screenshot `Screenshot_20261204_153442_Rivet_4_5rgb.jpg` shows Google's search field responding with recent-search suggestions while the Android keyboard is absent. The owner could type through Rivet's address field and saw the page-input failure on YouTube too. The suggestions establish that the page received the tap. The screenshot cannot establish which Android view had focus or whether an input connection was created.

Rivet clears the Android focus that the WebView needs to serve as the editor. `BrowserHost.kt:35–47` makes a `WebView` with the `AndroidView` factory context, places it in a `FrameLayout`, and attaches it to `BrowserSession`. Both the page's `ACTION_DOWN` listener and the WebView's focus-gain listener call `onPageInteraction()`. The touch listener returns `false`, so Chromium can still process the HTML tap. `BrowserScreen.kt:120,140,291` wires both events to the screen-wide `LocalFocusManager.clearFocus()`. The focus-gain listener can clear focus in the same handoff that gives it to the WebView.

The pinned Compose UI 1.7.8 source supplies the missing link. `AndroidView.android.kt:214,269` installs focus interop and obtains the factory context from the composition. `FocusGroupNode.android.kt:132–158` maps native descendant focus to a Compose focus target. `FocusOwnerImpl.kt:164–193` clears the owner as well as the Compose focus nodes. `AndroidComposeView.android.kt:895–899` calls `super.clearFocus()` when its host or a descendant has focus. Android `ViewGroup.clearFocus()` forwards the clear to its focused child. Android's IME requires a focused window and a focused, served editor. Chromium's `AwContents.onCreateInputConnection` delegates to its `ImeAdapter` for the page editor. Revoking native focus at the page handoff breaks that path. [Pinned Compose sources](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-android/1.7.8/ui-android-1.7.8-sources.jar) · [Android keyboard visibility](https://developer.android.com/develop/ui/views/touch-and-input/keyboard-input/visibility) · [Android ViewGroup](https://android.googlesource.com/platform/frameworks/base/+/a175a5b/core/java/android/view/ViewGroup.java) · [Chromium AwContents](https://chromium.googlesource.com/chromium/src/+/0b27b6c3e1db301c370bd6d3b34c34ae418da699/android_webview/java/src/org/chromium/android_webview/AwContents.java)

`RivetApp.kt:488–499` places the browser in the activity's Compose tree. The screenshot path uses the `MainActivity` window with edge-to-edge enabled and `adjustResize` declared (`MainActivity.kt:42–44`, `AndroidManifest.xml:38–42`). The browser page adds no window or IME-blocking window flags. `BrowserSession.kt:2008` attaches the supplied WebView. The ordinary page path uses the WebView's platform input connection without an override in Rivet.

Commit `6911a6d3` removed the explicit keyboard hide on page interaction. The owner-wide focus clear remained at `BrowserScreen.kt:140`. The remaining explicit hides belong to browser visibility and chrome actions (`BrowserScreen.kt:129–142,208`). A test that spies on `SoftwareKeyboardController.hide()` alone can pass while the page loses native focus.

`BrowserUrlFieldUiTest.pageTouchKeepsNativeEditorFocusAfterAddressEditing` reproduced the focus loss against production sources at `244ee95d` on Robolectric API 28. It focused the address editor, requested focus on the attached WebView, and sent the WebView an `ACTION_DOWN`. The WebView lost native focus. The fixture routes WebView layout and focus requests through Android's superclass methods, as Chromium does. Robolectric's default provider stub skips those calls. The assertion reads the WebView's actual Android focus state.

## Fix

Commit `099e1fc3` makes `BrowserHost.kt` request native focus on a page touch when the WebView lacks focus. The listener leaves the touch available to Chromium. The focus-gain listener and the page-to-screen focus clear are gone. `BrowserScreen.kt` hosts the WebView directly, and `RivetApp.kt` uses that same path. Address submit and browser close still clear chrome focus and dismiss the keyboard.

The WebView handoff tests replace the synthetic page callback tests in `BrowserUrlFieldUiTest.kt`. They exercise a native focus request, a page touch from the address editor, address selection after the next tap, and the absence of an explicit keyboard hide. That coverage supersedes `BrowserPageKeyboardWiringTest.kt`. `BrowserSourceSafetyTest.kt` follows the direct host path and retains its check that touching the page does not take over an agent browser run.

## Verification

| JiTTest in `BrowserUrlFieldUiTest` | `244ee95d` | `099e1fc3` |
| --- | --- | --- |
| `pageTouchKeepsNativeEditorFocusAfterAddressEditing` | Failed on the WebView focus assertion | Passed, including address blur and select-all on re-entry |
| `pageTouchTakesFocusFromTheAddressFieldWithoutHidingTheKeyboard` | Failed to focus the WebView | Passed, including zero explicit keyboard hides |

The local JUnit/Robolectric runner executed 263 browser tests across 71 classes with zero failures. Two additional `ChatViewModelTest` checks passed, `switchingProjectsDiscardsTheClosedBrowser` and `eachProjectKeepsItsOwnBrowserTabs`. The runner used the project's cached dependencies and the changed main sources. The browser suite used IPv4 loopback. Without that JVM setting, the loopback and reader-network tests also failed on the parent.

## Honest gaps

The tests verify Android view focus and address-field behavior. They do not run a Chromium page input connection or show the system IME. A live phone was unavailable. On the owner's device, the acceptance check is to tap a field in Google and YouTube pages, see the keyboard appear, and type into each page. The address bar should still select the URL on the first tap after returning from the page. No APK was built.

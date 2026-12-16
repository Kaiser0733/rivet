# H phone repair · companion screenshots and browsing

The installed b40beb08 pair treated a tiny list of URLs as the only places a
phone screenshot was allowed. In particular the direct Google shortcut led
immediately to a protected window. The user wants Android screenshots during
normal browsing. That does not authorize capture by Rivet or a provider.

## Behaviour brief

Follow owner references 09 and 10: near-black header, restrained round controls,
one shallow address field, content first. Apply **concentric-corners**: inset
controls use the same centre as their enclosing surface. Keep navigation and
secondary actions out of the page. One blue action for a change of control,
never a fake agent indicator. Short animation on opening the overflow only.

| Starting state | Action and expected result | Also try |
| --- | --- | --- |
| Launcher, built-in selected | Start on a clean local tab; Android screenshot works. Tap Google to open the real site. | Settings entry, light and dark, 360 dp, large text, rotate and return. No automatic request on launch. |
| Human page | Screenshot a settled Google result or Kaggle notebook/log. Capture must not change bridge status. | Repeat after a redirect, menu open/close, Home, second load. Keep authentication routes, active editing, prompt and download panels protected. |
| Address focused | Edit once, press Go or IME Go. Secure while editing and loading. | Rejected HTTPS, stop, tab switch, no second load on focus or rotation. |
| Watch fixture | Take over near the bottom; wait for input fence. Hand back in the header. | Stop beats a late result. Neither control appears for the personal, status-only profile. |
| User taps Close | Background the app without deleting the tab or clearing cookies. | Return, back/forward/reload, then explicitly Turn off to discard live state. |

Never export content, loosen the signed-in agent boundary, grant a new
permission, forward credentials, revive a protected address, replay a
submission or expose a stale tab to manual input.

## What changed and what stays private

The old positive list accepted only example-domain roots, RFCs and some
Python pages. The personal app now clears Android's
[secure window flag](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE)
on the empty local tab and ordinary **settled HTTPS pages**. The displayed
address must match that live visit and origin. A blocked popup does not change
the page. A credential-like host, path, query or fragment, nested URL escapes,
reserved domains, non-default ports, an unknown or failed page, an unresolved
action, watch or paused work, opening a load, a pending leave confirmation,
a permission or download panel, a focused address field, a detected keyboard,
or leaving the foreground keeps or restores protection.

This is intentionally **local user capture**. An ordinary page can include
personal content: the URL does not tell us whether the user is signed in or
whether an inline form is sensitive. No page or account is classified as safe
for the agent. The companion bridge stays status-only. Neither credentials nor
screenshots are copied into chat. There is no new permission or background
capture service.

Android 13+ still [disables Recents screenshots](https://developer.android.com/reference/android/app/Activity#setRecentsScreenshotEnabled(boolean)).
On Android 15+ the chrome also declares
[sensitive content during MediaProjection](https://developer.android.com/reference/android/view/View#CONTENT_SENSITIVITY_SENSITIVE);
an active sharing session can block screenshots. Older Android versions do not
offer this separation: a permitted recording may capture what the owner can
screenshot. Keyboard detection uses insets from Android 11, visible-frame
changes on Android 9 and 10. Hardware or floating keyboards and inline forms
without a URL change are not reliably observable. System policies, secure
video surfaces and DRM are outside this window's control.

## Device check still needed

Use the installed pair and a non-sensitive page. Check both system screenshot
keys and the result in the gallery, not only the absence of an error. Include
normal Google and a Kaggle log with no private data, then a sign-in URL before
entering anything (expect protection). Try a second load, Back, rotation,
brief Home, the overflow menu and the address keyboard. Do not send account
screenshots. Verify no automatic visit on restart and confirm cookies with a
normal manual visit; expiration and consent remain the website's decision.

## Host evidence

In a separate checkout at `b40beb08a93580653bf74128be1c19abde660a84` I copied
only the three candidate test files. On the original production code, 12/50
assertions failed across the API 28 and 35 runs: the new Google shortcut and
Kaggle cases, the changed Google expectation in the prior protection matrix,
the missing close action, and the position of Take over; also the API 35
sensitive-view declaration and the large-text action test. The other 38
tests passed. The same 50 cases passed on the repair. The original Google
assertion had encoded the old restriction; account and credential checks
remain in force.

Reproduce from `rivet-browser` with `:app:testDebugUnitTest` filtered to
`*BrowserChromeTest`, `*BrowserLauncherJiTTest` and `*CompanionHJiTTest`.
These exercise Android views and window flags via Robolectric. The device
engine and network are replaced by an inert port. The tests drive committed
page callbacks, prompt and transfer overlays, navigation, lifecycle restart,
activity recreation, keyboard insets, the watch/hand-back fence and the
status-only personal profile. A separate local graphics probe drew the native
view hierarchy at 360 dp in light, dark and 1.5× text settings; web content
was absent. This is not a handset screenshot or a Gecko test.

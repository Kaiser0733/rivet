# H phone repair · the two new-tab surfaces

The photo’s *You’re in control / New tab* header identifies the Rivet Browser
companion, not the browser embedded in Rivet. The embedded browser is still
a separate path, with a WebView inside the main activity. Its existing
normal-window capture policy does not use Android's secure window flag.

| State | Visible transition | Controls |
| --- | --- | --- |
| Companion launcher → empty tab | Centered Rivet mark, a single search/address field, explicit Google and Wikipedia shortcuts. No automatic web request. Ordinary Android screenshots remain allowed. | Theme follows the system. The short layout scrolls if the IME or large text takes space. |
| Type or pick a shortcut | One navigation on IME Go, inline submit after typing, or one deliberate shortcut; address field goes to top when the page opens. | Secure while editing/loading; no stale content during tab changes; sign-in and permission/download panels remain protected. Back, reload and tab actions keep their old meaning. |
| Embedded Browser → empty tab | Same search hierarchy inside Rivet's theme; a new page gets the familiar toolbar, without an extra blank-page instruction. | One editor, valid URI or query, Back, more/options, multiple tab selection and existing router. No window flag changed in the main app. |
| Agent watching, taking control or recovering | Do not substitute a start page for a live tab, repeat an action, or reclassify who can capture. | No engine, cookies, signed-in bridge access, provider or model-capture changes. |

**concentric-corners**: the centered search field and its inset action use
the same curve. Local Android capture is separate from agent capture and
screen sharing. The companion screenshot/privacy scope remains as in the
earlier [phone repair](h-companion-phone.md).

## Exact-build phone check

1. Open Rivet → Sidebar → **Browser** with Built-in selected. Take a local
   screenshot of the empty tab, enter a harmless Google query, and take one
   after the result loads. Verify the saved image, not just absence of a toast.
2. From the Android launcher open **Rivet Browser** (the separate app with the
   window-frame icon). Check dark and light; keyboard Go submits only once.
   On the clean tab, then the settled Google/Wikipedia home, take a local
   screenshot. Open a real sign-in page and check that the app requests
   protection before typing any personal information. Do not capture or share a personal page.
   Neither app should switch the selected backend or clear cookies.

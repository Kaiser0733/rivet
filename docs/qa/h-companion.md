# H · Rivet Browser

> Historical H behaviour up to b40beb08. The [phone repair](h-companion-phone.md)
> supersedes the narrow screenshot list and control layout described below.

## Behaviour brief (before edits)

Based on the phone FAIL and references 08–10. A dark, quiet control strip sits above a
light browser. Use **concentric-corners**: a rounded group and its inset action share a
centre (outer radius minus inset); generous touch targets and compact visual shapes.
One address field, one blue primary action, a real new tab with the existing portrait
inside a simplified browser frame. The overflow button reveals tabs, history and exit.
Use short feedback on deliberate controls, never animate a protective boundary.

| From → action | What the person sees | Sibling check |
| --- | --- | --- |
| Manual new tab → Android screenshot | Local capture works on an empty home and reviewed ordinary public pages | Protect before address editing, unknown sites, navigation, private content, account pages, prompts, background and any agent control. Recents and app capture stay blocked. |
| Built-in selected → launcher → Go | Browser stays in front, with a page or a clear failure in place | Settings launch and IME Go take the same path. A real foreground memory emergency releases the document, not the visible shell. Offscreen pressure still reclaims the engine. |
| Manual → Turn off → cold launch | Confirm discarding live content. Reopen on a useful new tab with one-tap Google, not a blank unavailable page. Remember the selected slot and normal Gecko profile | A short Home visit preserves a live page. Tab switch keeps only a safe in-memory home suggestion. No navigation on cold launch or text entry. |
| New tab → address, search or Google | A single deliberate Go or Google tap navigates; keyboard leaves, live site stays identifiable | No Google sign-in assistance, URL forwarding, refetch or typed text in logs. At most two slots, one live. |
| Eligible guest watch → Take over → Hand back | Visible owner; Take over fences work before input; Hand back requires a fresh public observation | No fake controls in personal mode. Stop or auth wins against late replies. |
| Install and open both apps | Companion shows the same crisp portrait and distinct window mark in both launcher and package viewer | Use the repository's exact high-resolution portrait; verify compiled artwork in the staged APK. |

Never select a browser for the user, replay a click or POST, revive a private page,
start a second agent owner, expose credentials/pixels to Rivet, enable signed-in agent
access, or hide an engine error. No dependency, secret, version or signing change.

The launcher and Settings route both use MAIN/LAUNCHER with no selection flag.
The phone report shows the process disappeared, not *why*. Test the app's own exit
paths separately from Android process death or a native crash, which need device evidence.

## Walk through the result

1. Leave built-in selected. Launch **Rivet Browser** directly; the local home needs no
   service handshake. Enter a public example domain, try both Go and the keyboard,
   then repeat from Settings. Neither route changes the selected browser. If Android
   reports real foreground pressure, the companion drops the live document and
   shows **Low memory. Page closed. Enter an address to continue.** A subsequent
   Go is a new human action. Stale trims do not close an otherwise healthy launch.
2. Open **More** (⋯). Check the selected slot, history controls, and the test ID on
   a staged build. Back dismisses this menu before touching page history. Switch
   between two tabs, cancel a close once, confirm once. A third tab is refused.
3. Brief Home → return should keep the live visit. More → Turn off → Continue
   closes the page. Reopen from the launcher: the local **New tab** home is useful
   even offline. Tap **Google** to navigate directly. No network request at launch,
   no recovery of a login URL, search or form. No profile clearing, private-mode
   change or cookie export. The Gecko profile remains responsible for cookie expiry.
4. Try an Android screenshot on an empty local home, then on a settled public
   example page. Try again while editing and on an account page *before entering
   any data*. Those must remain protected. Check Recents and Back. Never send a
   screenshot of an account, credential or personal page.
5. If testing a permitted guest-control fixture, verify Take over → paused →
   Hand back and Stop. Personal browsing is **not** that fixture. The signed build's
   bridge remains status-only. No agent action, screenshot or sign-in is enabled.

### Evidence boundaries

- Gecko's personal profile has no trustworthy general signed-out signal.
  Local Android captures are intentionally limited to a clean home and settled
  example.com/.org/.net roots, static RFC text/HTML and the Python standard-library,
  tutorial or reference paths in `UserCapture.kt`. Queries, fragments, arbitrary
  paths, unknown sites, Google, Kaggle, transfers, permission panels, navigation,
  editing, background and non-human control remain protected. This is not
  unrestricted screenshot support. Recents capture stays disabled on Android 13+.
- The Android [pressure callbacks](https://developer.android.com/reference/android/content/ComponentCallbacks2)
  are not guaranteed before process death. A simulated trim can prove that the
  app no longer asks Gecko to exit during manual foreground Go. It cannot establish
  a specific OEM kill, native crash, or repair on the original phone.
- The [adaptive icon](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)
  reuses Rivet's unmodified 432 px portrait with a separate vector frame. The
  application icon also supplies the launcher icon. The old stage must not inject
  a second application icon. Verify both resource references and the exact artwork
  in the next test pair. Native host previews are not screenshots from a launcher.

### Host checks

- `CompanionHJiTTest`: unchanged installed parent `8f3e960e` plus that test file,
  **0/12** (each expected assertion failed), then **12/12** on the candidate.
  Six cases × API 28 and 35: local screenshot boundary, live foreground pressure
  and second Go, stale pressure, confirmed Turn off and cold Google shortcut, menu
  and control labels, and adaptive icon loading. Real Activity, Android UI, an inert
  browser port. No remote account or actual website was contacted.
- Offline Kotlin + Android resources + Robolectric: **157/157** companion tests,
  including the retained background shutdown check and new capture controls.
  One extra development-only native graphics probe rendered the home, menu and
  64/192 px icons. The first pass exposed a left-aligned New tab heading; centred
  and rerendered. The probe and private references are not shipped.
- AAPT2 35 linked only the resources for an independent art check. **10/10** checks
  passed including wrong resource IDs, redirected variants, duplicate members,
  modified vector data and a one-pixel change. This does not verify the eventual
  qualified, signed pair or claim a phone verdict.
- Gradle confirmed **157/157** for debug and **157/157** for release-variant
  unit tests on the inert app. The extra graphics probe passed in debug. The old
  inert inventory rejected the new files; `verify-pair.py inert` now checks exactly
  four additional file paths and SHA-256 hashes. Both real AGP resource inventories
  and merged manifests passed. Python QA **27/27** including rejection of an
  additional variant and a change to each asset. The debug linked XML graph and
  decoded portrait match the independently compiled artwork.

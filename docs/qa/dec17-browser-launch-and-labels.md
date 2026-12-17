# Companion launcher, ownership and version receipt

Base: `0207b074c99e67a0864862218f8e64d2b1d2c6bf`. The two companion source sets
match `8563a7ef` byte for byte. The tester reported three closes through the
launcher Go with built-in selected and a working Settings route. The report
also says the selector was left at Choose app. The companion doesn't read
that preference; its launcher and Rivet Settings both target BrowserActivity.
The launcher needs no handshake, login, route grant or pending chat.

| State | Action → result | Never |
| --- | --- | --- |
| Cold companion launcher, built-in selected or Choose app | Type `example.com`, tap Go. Load it once in the companion or keep the shell up with the real failure. IME Go and Settings entry follow the same rules. | No route change, automatic retry or silent deliberate close. |
| Returning while automatic shutdown is queued | If Android already reports the process foreground or visible, cancel the shutdown even if `onStart` is still pending. Keep the loaded tab; a new Go is one new navigation. | No claim the OS will keep the process alive; no replay of a form or earlier Go. |
| True background idle/pressure; explicit Turn off | Genuine background teardown and the Turn off confirmation still work. | No cancellation of an explicit Turn off. No retaining credentials in a trace. |
| Personal companion, including after Go, More and reopening | Show Agent access is off. Both ownership buttons are absent; the person controls the tab. | No inert controls, no invented transfer, no grant. |
| Authorized public-session host fixture | Take control revokes immediately and waits for the input barrier; Hand back requires the same eligible visit and a fresh observation. A stale reply cannot revive revoked access. | No change to shipping status-only companion or built-in signed-in access. |

The source race was between a queued background shutdown and delivery of an
Activity lifecycle callback. The last check now uses [Android's own process
importance](https://developer.android.com/reference/android/app/ActivityManager#getMyMemoryState(android.app.ActivityManager.RunningAppProcessInfo))
before making automatic shutdown irreversible. This does not establish why
the installed copy exited. A native Gecko crash or an Android kill remains
an independent possibility. If it recurs, retain the exact signed pair's
source/workflow receipt and collect the reason class from Android's historical
process exits and the time/Activity transition; do not capture private URLs,
page content, or raw Gecko logs. [Gecko runtime shutdown](https://searchfox.org/firefox-main/source/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/GeckoRuntime.java)
invalidates sessions and is not a load retry.

## For the next authorized pair only

The tested About and Browser footer showed `H test · 14d56d3cc2e9` even
though the source has no badge renderer, `test_build_id` resource or
version suffix. The prior stage's `h-test-label.py` overlay is separate
from product source. Normal aapt badging alone cannot detect it: the report
had 2.2.0/46 on both apps. The exact tested stage worktree and binaries were
not available to inspect here.

1. Start the stage from a clean checkout of the exact gated product SHA.
   Don't apply `h-test-label.py`, bring over a generated `build_id.xml`, or
   reuse earlier staged app outputs. Retain existing source, engine, hash and
   signer pin checks without loosening them.
2. After the authorized kit prepares the checkout, before either app builds:
   `python3 scripts/verify_plain_app_labels.py source "$PRODUCT_CHECKOUT"`.
3. Before signing and again before delivery, run the same read-only verifier
   on the exact staged pair:
   `python3 scripts/verify_plain_app_labels.py pair --aapt2 "$AAPT2" --code "$PINNED_CODE" --version "$PLAIN_VERSION" "$RIVET_INPUT" "$BROWSER_INPUT"`.
   Point the final check at the signed inputs. The verifier checks each
   package's exact plain badging and the offending label/identifier
   in resource and DEX payloads. The normal main-app release verifier also
   checks the payload. This supplements, not replaces, provenance
   and signature checks. Save the exact source and pair digests with the
   receipts; use a plain About version and no Browser footer.
4. On the next approved install-over, retest the launcher icon in both
   selection states, then the Settings route, Home/reopen and More. Check
   that both labels are gone and the personal header says agent access is
   off. Do not count absent eligible agent access as a failed hand-back.

No APK, staging, signing, native browsing, device memory or physical
launcher result was produced here. The local UI and shutdown path do not
change the chat prompt, tool schema, request bodies, comparison costs or
provider call count.

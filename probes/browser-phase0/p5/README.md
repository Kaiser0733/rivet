# P5 · Can a killed browser bring back both tabs and the same account?

**Phone gate:** three independent trials on the target low-RAM handset. A Python cookie jar, an emulator, a fresh app launch without a proven kill, or the one-tab P1 shell does not count. This folder is a disposable diagnostic, not Rivet or the proposed companion. It does not contact Google, use a model, or bind an AIDL service.

**Recorded status (2026-12-10): BLOCKED-ON-DEVICE, 0/3 handset trials attempted.** `adb devices -l` listed none. On the host, 18/18 tests passed: nine real loopback CLI/HTTP tests, six ADB-control tests with a test double, and three evidence-pairing tests. API 37.2, build-tools 36.0.0, JDK 21.0.13.1 and Gradle 9.6.0 built both diagnostic APKs from the same sources, 47 tasks each. `apksigner verify` passed (v2); `aapt` confirmed the intended package and single ABI in each. The following are observed debug artifacts, **not** release or phone-memory measurements; local debug keys can give a different rebuilt hash.

| Debug ABI | Bytes | SHA-256 |
|---|---:|---|
| arm64-v8a | 204,309,843 | `3a01003ea311840b90f28388c1baf5d6913355543d6e9b0fedf816216a7b024a` |
| armeabi-v7a | 163,039,209 | `1c3d42b58fb6b0e42c92fa44c6aa09294d48fed828737d84d0906a545a99a09d` |

## Prepare once

1. Use one disposable USB-connected Android handset, Android 8 or later, with USB debugging authorized, a default Home launcher, and the screen unlocked. Do not use a personal browser profile or account. Note handset model, Android version, ABI and RAM class in the run notes. Turn on airplane mode and turn **both Wi-Fi and mobile data off**. Leave USB connected. Only the host needs internet to get build dependencies.
2. In this directory use Python 3.10+, JDK 21, **Gradle 9.6.0**, Android SDK command-line tools/platform-tools on PATH. Set `ANDROID_HOME`. See [Gradle distributions](https://gradle.org/releases/) and [Android command-line tools](https://developer.android.com/tools/sdkmanager). The standalone shell uses AGP 9.5.3, API 37.2, build-tools 36.0.0 and [stock GeckoView 162.0.20261204170453](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/). No change to Rivet's main build.
3. Build only the chosen diagnostic debug ABI and install it:

   ```sh
   sdkmanager 'platforms;android-37.2' 'build-tools;36.0.0' 'platform-tools'
   adb -d shell getprop ro.product.cpu.abilist
   # Use armeabi-v7a instead if the phone has no arm64-v8a ABI.
   gradle --no-daemon -p shell -PprobeAbi=arm64-v8a assembleDebug
   adb -d install -r "$(find shell/build/outputs/apk/debug -name '*-debug.apk' -print -quit)"
   adb -d reverse tcp:8765 tcp:8765
   python3 -m unittest discover -v
   ```

   Package: `online.vastraalabs.rivet.probe.p5`. Do not install over Rivet, P1, or another browser. The port is forwarded by USB to a server bound to the host's **127.0.0.1**; no LAN listen address, public tunnel or live site.

## Three phone trials

Use two terminals in this directory. In **both** set `E` to the same private host folder; create it once, outside the repository. Each run refuses to overwrite an evidence file. Use `N=1`, then `2`, then `3`. Do not discard an observed failed run and report a later 3/3 as if it hadn't happened.

1. **Terminal 1:** clear only this disposable package **before the trial**, never between kill and restore. Start the fixture and leave it running:

   ```sh
   PKG=online.vastraalabs.rivet.probe.p5
   adb -d shell pm clear "$PKG"
   python3 -u fixture.py --trial "$N" --out "$E/t$N-origin.jsonl"
   ```

   It prints a new run ID and a random `fixture-…` account. There is no password. No tab serves an account page without the persistent, run-scoped HTTP-only cookie. Every account-page response has `Cache-Control: no-store` and a new marker.

2. **Terminal 2:** start the diagnostic with the run ID. The extra only fills an input field; it cannot log anyone in. You can instead tap the app icon and type the ID.

   ```sh
   PKG=online.vastraalabs.rivet.probe.p5
   RUN=$(python3 -c 'import json,sys; print(json.loads(open(sys.argv[1]).readline())["run"])' "$E/t$N-origin.jsonl")
   adb -d shell am start -W -n "$PKG/.ProbeActivity" --es fixture_run "$RUN"
   ```

3. **Phone:** tap **Open fixture login**, then tap **Sign in to the fixture** exactly once. Tab A appears. Record A's displayed marker and synthetic account. Tap **Add second tab B**. Record B's marker and confirm the same account. Wait for the header to say `Tabs: 2` and `Saved: tab/A, tab/B`. The saved header is not evidence of a signed-in page; read the page itself.
4. Leave the correct tab visible:

   | Trial | Selected page immediately before kill | ADB kill |
   |---|---|---|
   | 1 | B, slot 2 | `am force-stop` |
   | 2 | Tap slot 1; leave A, not the newest tab | `am kill` after Home |
   | 3 | Tap slot 1 then slot 2; leave B | `am force-stop` |

   Read the actual body and use the marker displayed on each tab. If switching caused a reload, use the updated marker. In **Terminal 1**, type `cut 2 SELECTED SELECTED_MARKER OTHER_MARKER ACCOUNT` with the actual values, not the words in capitals. Wait for `{"phase": "kill"}`. Do not switch away yourself or enter a URL.
5. **Terminal 2:** run the device helper:

   ```sh
   python3 handset.py "$E/t$N-origin.jsonl" --out "$E/t$N-device.jsonl"
   ```

   Keep watching the phone. The helper sends it Home, runs the selected kill, and checks that **all observed package processes disappeared**. At its first prompt, type `background` in Terminal 1; then press Enter in Terminal 2. Do not tap the icon. An explicit ADB broadcast starts the test package with no Activity. The cold receipt must show a **different** main PID, the same run and selected slot, and two real Gecko restore calls. The helper samples Home focus and that PID for at least 30 seconds and requires two matching callbacks from Gecko. The app must never come forward or show a sign-in prompt during this stage.
6. At the helper's next prompt, type `foreground` in Terminal 1; then press Enter in Terminal 2. The helper launches the main Activity **without** a run ID, URL or login, and requires the same background PID. On the phone, wait for the page. **Before switching or reloading**, record which slot, page and account are visibly selected. Fail if it opens login, the wrong page/account, or the wrong number of tabs. If the screen stays blank, do not open a new URL to fix it.
7. On the **already-restored** selected page, tap **Reload current**, wait for the account/marker, and record them. Tap the existing other slot, verify its page and account, tap **Reload current**, and record its fresh marker. Never retype a URL, tap login again or add a replacement tab. In Terminal 1 enter `finish 2 FIRST_VISIBLE_PAGE FIRST_FRESH_MARKER OTHER_FRESH_MARKER ACCOUNT`. This first page is the one you observed **before** switching. Copy markers from the handset, not the JSONL. `FIXTURE_MATCH` alone is not a device pass.
8. Repeat from step 1 for the next trial. After all three:

   ```sh
   python3 score.py "$E"
   adb -d reverse --remove tcp:8765
   ```

   Keep both ledgers per trial plus the operator observations (including whether Home stayed visible, correct *first* page and account, and any failures). The scorer matches the run IDs and PIDs, both kill boundaries, Gecko acknowledgments and two independent post-UI markers per trial. It rejects a marker minted while the app was still in the background, even if it matched the origin's foreground phase. Share only the synthetic result, not raw device dumps, a serial number, key material or anyone's browsing history.

## Reading the result

- **PASS** only when 3/3 physical trials match: two correct pages, correct first selected tab and account, fresh server responses from both restored tabs, no unsolicited login screen/request/POST or unauthorized tab response after the cut, and no foreground jump on headless relaunch. A fixture match without completed ADB evidence and the operator's observations is insufficient.
- If a correct setup **reproduces** loss of a tab, wrong selection/account, a new sign-in, or activity surfacing on the background path, record **FAIL** with the pair of ledgers. Suggested fix: persist selected slot with each tab's Gecko checkpoint, restore only in the existing regular profile, and leave missing/invalid state visibly unavailable rather than recreating login or a saved URL. Pin the failing case before testing again.
- Missing phone, unauthorized USB, package not actually killed, unsupported headless launch, server interruption, missing callback evidence or a mistyped marker means **incomplete**, not a pass. Preserve the cause. App-initiated foreground/auth changes on a supported path are failures, not operator incompletes.

### What the forced background entry does and does not prove

`am kill` only kills background processes Android considers safe to kill. Swiping a task away, pressing Home or seeing the command exit zero is not evidence of process death. `am force-stop` kills the package **and marks it stopped**. A stopped package does not in general relaunch itself. In trials 1 and 3 only, the ADB-only receiver is explicitly targeted with `--include-stopped-packages`. Trial 2 does not use that override. All three require absence of the old processes, a new cold process and **the same new PID** on foreground open.

The receiver has the platform `DUMP` permission restriction and accepts no URL or credential. It invokes the same `GeckoSession.restoreState` path as a cold Activity. The saved objects are real `SessionState` callbacks, not hard-coded destinations; [Mozilla documents the distinction between session state and browser profile](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/GeckoSession.html). The account is independently checked by the origin, not inferred from a tab snapshot. No fresh URL is opened on relaunch. For Android command behavior see [ADB shell activity-manager commands](https://developer.android.com/tools/adb).

This tests **what happens if Android starts this fixture process**. ADB's explicit privileged trigger and status polls do **not** prove that Android will spontaneously restart a force-stopped app, let the future Rivet client/service launch it in the background, or let it survive indefinitely unattended. Check future production entry points separately. The result concerns a synthetic persistent cookie and ordinary fixture tabs, not real SSO, expired/session-only cookies, private profiles, or form-submit replay.

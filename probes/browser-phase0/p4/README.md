# P4 · phone cost

**BLOCKED-ON-DEVICE.** This is a test kit, not a memory result. Use the weakest **physical** handset the owner intends to support, the real Rivet app, and the release-config P1 Gecko shell. One active tab. The shell is not the future full companion. No Google account, authentication, external browser or real project belongs in this probe.

Decide the handset and **strict combined PSS ceiling in KiB before trial 1**. Neither the Phase 0 brief nor the planning notes approve a numeric ceiling. Engine estimates, APK bytes, heap caps and % of device RAM are not that ceiling. `UNSET` allows a practice run only; do not fit a limit to its results. Record a new, prospectively locked three-run series if the target, cap, workload or either build changes. P1 remains the design kill gate.

## Get the two apps ready (once)

Use a test phone/profile with no unrelated activity or data. Rivet's bundled Python workload needs arm64. If the weakest target cannot run it, record that incompatibility; **do not substitute a stronger phone**. Use a desktop with Python 3.9+, Android platform-tools, USB debugging and a trusted cable. Commands below use a POSIX shell. `ROOT` is this branch's checkout; `P4=$ROOT/probes/browser-phase0/p4`. Never uninstall someone's normal Rivet to resolve a signature conflict.

1. Use an existing verified, non-debuggable Rivet build from base `f307ff792d22e4f89f7c62f8d84b44ce165181b3`, or make the isolated test variant below in a **disposable checkout**. Record the input commit, build type and APK SHA-256. A debug APK or merely changing the display name is not release config.
2. For the stock companion shell, follow [P1](../p1/README.md) for its pinned SDK and Gradle prerequisites. With that Gradle 9.6.0 on PATH, from `ROOT` run `gradle -p probes/browser-phase0/p1 -PprobeAbi=arm64-v8a assembleMeasure`. Use `probes/browser-phase0/p1/build/outputs/apk/measure/p1-measure.apk`. `measure` inherits release and uses a disposable local signing key. Do not use `assembleRelease`, production keys, the P1 debug artifact, or publish either app.
3. To build real Rivet locally when needed: from `ROOT`, run the exact **Build pinned llama.cpp JNI library (arm64-v8a, CPU)** step from [the base build](../../../.github/workflows/android-build.yml), with `LLAMA_CPP_TAG=v0.9.0`, `LLAMA_CPP_COMMIT=cd959bae99ff4bed22bef2604f45241c09bbb8c8`, NDK `27.2.12479018`, and `ANDROID_HOME` set. This stages the same native `.so` as the base, so APK-size figures are comparable. Use JDK 17 or 21, SDK 35 and Gradle wrapper 8.13. Then run:
   ```sh
   ./gradlew -I "$PWD/probes/browser-phase0/p4/rivet-measure.init.gradle" :app:assembleP4Measure
   # Test-only APK: app/build/outputs/apk/p4Measure/app-p4Measure.apk
   ```
   The init script adds a release-derived, non-debuggable, locally test-signed variant only for this invocation; no product Gradle file or version changes. Build in a clean test environment with **no production signing variables**. This variant has Rivet's real package ID and cannot coexist with a differently signed install. Missing packaged native inputs make size comparisons invalid.
4. Select an authorized device via `adb devices -l`, set `S` to its exact serial and install the matching test APKs on a **clean test handset**: `adb -s "$S" install PATH_TO_APK` for each missing app. Never overwrite an incompatible install. Confirm builds with `apksigner verify --print-certs PATH_TO_APK` and record provenance; `capture.py plan` checks installed APK hashes/total split bytes and rejects debuggable builds. It does not prove which Gradle variant was built. Use a fixture-only profile, with an already approved provider configured inside Rivet. No provider credentials go into these commands, the fixture or the report.
5. Stage the worker once (fresh folder name, not an existing project). On phone: open Rivet → **Projects** → **Open another folder** → Documents → the new folder → **Use this folder** → **Allow**. Start a new project chat. Make sure its sandbox/Python works. Do not enable Termux for this task.
   ```sh
   ROOT=$PWD; P4="$ROOT/probes/browser-phase0/p4"
   # Set S first. Set E to a NEW host directory outside the repo.
   E=$(mktemp -d); F="RivetP4-$(date +%s)"
   adb -s "$S" shell mkdir "/sdcard/Documents/$F" && \
     adb -s "$S" push "$P4/rivet_work.py" "/sdcard/Documents/$F/rivet_work.py"
   adb -s "$S" reverse --no-rebind tcp:8764 tcp:8764
   python3 "$P4/capture.py" plan "$E" --serial "$S" --target 'OWNER-DESIGNATED MODEL/RAM' --limit-kib UNSET
   # Replace the target and UNSET with the approved value BEFORE recording a scored set.
   cp "$P4/RESULT.md" "$E/result.md"
   python3 "$P4/fixture.py" "$E/fixture.jsonl"   # leave running for all three trials
   ```
   Other terminals need the same `S`, `E`, and `P4`. The fixture listens only on PC loopback, reached via USB reverse. Don't expose the port to the network. It accepts no credentials. The plan and recordings refuse to overwrite prior files.

## Tap checklist · repeat in order for N=1, 2, 3

Keep the same device settings/app builds, provider/model, cable, background conditions and one-tab policy. Record Android build, physical RAM, available storage/battery and thermal or battery saver state; do not turn off memory management. Don't keep your normal chat or account onscreen. Do not cherry-pick runs. Don't force-stop either app **during** a measured trial.

1. Set `N=1` (then `2`, `3`). Before starting the recorder: **only on this disposable setup**, cold-stop both P4 apps; leave other system behavior alone. Then start the recorder and wait for its “Recording” line. This also establishes an idle baseline. On API 30+ you can take scoped `dumpsys activity exit-info "$pkg"` snapshots before/after as supporting evidence. Attribute only new exits in the recorded time range; a deliberate pre-run stop is not a failure. Never clear device logs.
   ```sh
   R=com.kaiser.rivet; C=online.vastraalabs.rivet.probe.p1
   adb -s "$S" shell am force-stop "$R" && adb -s "$S" shell am force-stop "$C"
   python3 "$P4/capture.py" record "$E" "$N" --serial "$S"   # leave in a separate terminal
   ```
2. On the phone: tap **Rivet** → the selected fixture project → a new chat. Send the prompt below with the current N. Approve this one synthetic sandbox command if Rivet asks. Wait until the PC fixture terminal shows `run N: worker-start`. A desktop Python worker, Termux or an idle Rivet is **not** a substitute. If the model refuses, a provider is unavailable, or the 100-second worker times out because of setup, preserve the run as incomplete, not a product death.
   > Use the Rivet sandbox in this project, not Termux or the browser. Run `python3 rivet_work.py N` with `run_command` and `timeout_ms` 120000. Wait for it to finish; report its last line. Do not edit files or use other tools.
3. While the worker is running, from the PC launch the **cold** P1 companion directly to its screen. Save Android's launch output; `am start -W` measures activity launch, not time until the inventory is usable. Confirm the companion main had no PID before launch. Do not tap Account or Fresh Drive.
   ```sh
   adb -s "$S" shell am start -W -n "$C/.ProbeActivity" | tee "$E/launch-$N.txt"
   ```
4. On phone: **Fixture** → type `http://127.0.0.1:8764/run/N` with the digit → **Open**. Note the page ID printed in the header. Tap **Sort inventory**. The page lays out 4,096 sorted table rows and stamps its filtered count/checksum. Keep the result on screen until the recorder prints **at least two complete numeric samples** with both mains, the Gecko tab service, and Rivet's Python child. `None` or missing children is not zero. Tap **Confirm result**. The fixture validates the result server-side: run 1 `259-69685866`, run 2 `258-68249809`, run 3 `260-69484686` (fixture oracles, not measured phone values).
5. Tap Android **Recents** → **Rivet**. Verify the command is still running. Do not resend it. Wait for one complete PSS sample while Rivet is foreground. **Recents** → **Rivet P1 probe**. The same table and page ID must still be present without loading again. Tap **Finish after return**. The fixture enforces one document load, the same server-issued page ID, hidden → shown, and a completion marker while the worker is active. It saves rejected reloads, incorrect results and ordering errors instead of silently retrying.
6. **Recents** → **Rivet**. Require a successful tool result `RIVET P4 N complete: 16384 rows; checksum 134209536; … passes` and the PC event `worker-done`. Record both; don't accept a model's statement without the tool result. Leave the companion alive and capture one final two-app sample (Python exiting *after* worker completion is expected). Stop the recorder with Ctrl-C **before** the next pre-run force-stop. Record the run in `result.md`, including any failure and the first timestamp/PID/page ID. Repeat all steps; do not reconnect, relaunch or refresh to repair a failed run.
7. After all three, stop the fixture, remove **only this mapping** via `adb -s "$S" reverse --remove tcp:8764`, then `python3 "$P4/summarize.py" "$E" | tee "$E/summary.txt"`. Keep the original private records. Publish only the redacted measurements and failure reasons, not device serials, full device logcat, chats or unrelated app data. If actual on-device storage cost is wanted, also record Settings → Apps → each app → **Storage & cache** → app/data/cache separately. APK bytes alone do not include extracted code or profile data.

## Score the evidence, not the host checks

* PASS only if **all three** measured runs complete on the declared weakest handset: both real workloads overlap; no app kill, active renderer loss or reload loop; companion tab and page ID survive the round-trip; and every valid combined sample is **strictly less than** the predeclared limit. Sign the record after checking both mains, the active Gecko service and the live Rivet worker against the per-PID roster. Capture covers launch, work, away/return and completion. A single failed run fails the series; never average away its peak or replace it silently.
* PSS is process memory adjusted for sharing. `dumpsys meminfo -s --local --package` finds package-loaded processes. Scoped service ownership and recursive `ps` descendants add isolated/oddly named renderers and native workers; PIDs shared by multiple queries count once. The sampler stores individual PSS, attribution, PIDs, start/end times and roster changes, not an instantaneous system-wide maximum. It excludes unrelated apps and does not sum RSS or `MemTotal`. Android's [meminfo guide](https://developer.android.com/tools/dumpsys#meminfo) explains the metric; [AOSP's implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android15-release/services/core/java/com/android/server/am/ActivityManagerService.java) documents package mode.
* Review `am_proc_start/died/kill/crash/anr`, PID changes and new scoped exit reasons alongside the page events. Validate service membership on the device (`adb -s "$S" shell dumpsys activity services "$C"`): pinned Gecko tab process suffixes are `:sandboxed_tab_disable_art_image_N` and `:isolatedTab_disable_art_image_N`; include any GPU/socket/helper service alive as well. If OEM names differ, document the positive owner/renderer mapping, never guess. A main PID change, real kill, active renderer death/reload or measured PSS at/above the cap is FAIL. Preserve first failure and preceding samples; finishing on retry is not a pass. If memory is too high, profile the biggest attributed process and reduce concurrent renderers/inactive tabs, then rerun an entire locked set; do not silently loosen the ceiling.
* Missing predeclared cap, missing process attribution/worker overlap, missing event stream or foreground/background/return samples, unsupported dumps, unknown artifacts, an emulator or missing target handset means **unscored/BLOCKED-ON-DEVICE**, unless separate confirmed evidence already establishes a real failure. Short peaks between PSS samples are unobserved, not guaranteed below budget. A thin-shell pass would only justify proceeding to the fuller P6 implementation, not guarantee production cost.

Host-only regression entry point: `cd probes/browser-phase0/p4 && python3 -m unittest -v test_p4.py`.

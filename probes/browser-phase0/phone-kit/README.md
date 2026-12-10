# Rivet Browser Phase 0 phone kit · v1

**P4 and P5 are both BLOCKED-ON-DEVICE.** This kit contains the operator instructions and source, not APKs or handset results. Finish both phone checks before the whole-task P6 run.

## Start here

Use a USB-connected physical test phone and a disposable profile. Do not reuse the signed-in P1 profile or clear a personal install. Unzip to read the checklists. Build from this exact published source revision in a separate checkout; the ZIP is not the full Rivet repo:

```sh
git clone --no-checkout https://github.com/Kaiser0733/rivet.git rivet-phase0-phone
cd rivet-phase0-phone
git checkout --detach 7b5d0893014a925fb6ebcd9415d99e9892e2508f
```

From that checkout, use `probes/browser-phase0/p4/README.md` and `probes/browser-phase0/p5/README.md` for the exact numbered instructions. The packaged copies are unchanged. For both Gecko shells, use JDK 21, Gradle 9.6.0, Android SDK 37.2 and Build Tools 36.0.0; use Python 3.10+ on the PC. Keep host evidence outside the repo and use separate folders for P4 and P5.

## P4 · phone cost

1. Name the weakest supported handset and agree the **combined Rivet + companion PSS cap in KiB before trial 1**. The cap is **UNSET**. A practice run does not count toward a pass. Do not substitute a stronger phone if the target cannot run the arm64 Rivet workload.
2. Use verified non-debuggable Rivet from base `f307ff792d22e4f89f7c62f8d84b44ce165181b3`. If needed, use the [P4 build steps](https://github.com/Kaiser0733/rivet/blob/7b5d0893014a925fb6ebcd9415d99e9892e2508f/probes/browser-phase0/p4/README.md#get-the-two-apps-ready-once) for the pinned native library and release-derived Rivet test variant. That task uses Rivet's SDK 35/Gradle wrapper 8.13 and writes `app/build/outputs/apk/p4Measure/app-p4Measure.apk`.
3. From the checkout root, `gradle -p probes/browser-phase0/p1 -PprobeAbi=arm64-v8a assembleMeasure` builds `probes/browser-phase0/p1/build/outputs/apk/measure/p1-measure.apk`. Use that test-shell variant, **not** P1's sign-in APK. Both builds are for private testing, not a release.
4. Follow the P4 checklist: real Rivet sandbox worker and one synthetic tab over USB port **8764**; three cold trials, with both apps still alive after returning to the same page. Keep the three recordings and the blank `RESULT.md` copy with its cap filled in. Pass needs all three runs and every valid combined sample strictly below the agreed cap.

## P5 · tab and account restore

1. In the checkout's `probes/browser-phase0/p5`, run `gradle --no-daemon -p shell -PprobeAbi=arm64-v8a assembleDebug`. The artifact is `shell/build/outputs/apk/debug/p5-debug.apk`. Use `armeabi-v7a` only if the handset has no arm64 ABI. Its package is `online.vastraalabs.rivet.probe.p5`, not the P1 shell or Rivet.
2. With Wi-Fi and mobile data off, follow the P5 checklist over USB port **8765**. The account is invented by the fixture. Prove the package was killed, restart it with Home still visible, then open it and confirm the selected tab, both pages and fresh markers. Score three trials using `score.py` and keep both ledgers per trial, including failures.

After extraction, `sha256sum -c SHA256SUMS` checks the bundled files (macOS: `shasum -a 256 -c SHA256SUMS`). No Google account, real login, API key, phone serial or raw logs belong in the handoff.

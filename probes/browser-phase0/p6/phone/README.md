# Phone-only P6 Quick Test

[One-page tap guide](START-HERE.txt). The Quick revision is a private, fake-site diagnostic, not a full P6 gate. The original phone-only APKs and their observed failures are historical evidence, not migrated or rerun as evidence for this build. Quick uses two separate probe-only package IDs, a fresh matching disposable signer, and separate result storage. It does not replace Rivet, P1 or the earlier P6 apps.

Install both APKs, turn Airplane mode on and Wi-Fi off once, and open **P6 Quick Test**. Tap **Run A** or **Run B** once. The separate **P6 Quick Browser** home-screen icon opens only an explanation of its role. It cannot start a fixture or a trial; the signed runner still opens the protected browser itself. The tap authorizes only the offline synthetic flow. A covered companion activity keeps its normal secure-window protection and returns to one count-only line per trial. No screenshot is needed; copying a result is optional and never sends it. Airplane mode plus no Android network remains a real setup boundary, not an in-trial input or proof about all device traffic.

The companion's independent local automatic operator runs the real protected fake sign-in, rejects private Binder reads/actions, and, in B, revokes and releases the held callback before browser fire. It exercises the same checkpoint, revocation/reset and new-epoch machinery, but does not claim a human takeover or consent tap. The fixed semantic stub still selects current references through real signed AIDL; it never fetches the answer from the origin. There is no AI model, provider, API key, or download other than the two APKs.

The independent loopback fixture counts each arriving save before validation and accepted writes separately. A needs exactly 1 arrival/1 write, correct separate label values and freshly read receipt. B needs the real rejected held callback, a new epoch and full fresh snapshot, exactly 0 save arrivals/0 writes and original label state. Both need true unbind/rebind, producer quiescence, a separate real positive control (1/1) and a fully drained origin. An interrupted, unknown, partial, late or truncated trace never proves zero. Ledger completion and diagnostic coverage are reported separately.

Each copied line contains only run letter, attempt number, fixed status, counts and named sampled channels (matches/samples). The private match classes remain internal counts only. A raw canary match in an observed channel still fails; an unobserved required channel is not clean. The shipped legacy 4/10 aggregates cannot reconstruct attribution. Android's secure window blocks ordinary capture by design; the app does not disable it or rely on it to certify Recents, composed screenshots or OS-wide privacy. The companion's own log witness covers only the selected process/range, not other Gecko processes, crash stores, Android buffers or native dumps. See [Android's secure-window reference](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE), [Recents-only API](https://developer.android.com/reference/android/app/Activity#setRecentsScreenshotEnabled(boolean)) and [Logcat buffer scope](https://developer.android.com/tools/logcat).

## Maintainer build (not phone setup)

From this directory with JDK 21, Gradle 9.6, SDK 37.2 and build tools 36:

~~~sh
python3 build_pair.py --abi arm64-v8a --out /path/to/empty/directory
~~~

The wrapper creates a temporary signer, verifies both package IDs, stock Gecko native library and APK signatures, and writes public hashes. The signer is not shipped. Use x86_64 for developer-only Android validation. There is no release variant. Host tests and emulator observations do not count as the owner's handset result. [The original P6 criteria](../README.md) are unchanged; full P6 still requires separately verified physical, real-model, human-control and privacy evidence.

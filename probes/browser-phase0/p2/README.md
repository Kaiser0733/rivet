# P2: who can call the heartbeat?

Two tiny offline Android apps: a test service and a test client. The client sends a random trial nonce through an explicit AIDL binding. No browser, model, accounts, Internet permission, production keys or Rivet installation. The client runs in its own app UID, not as ADB shell. The main matrix installs one client and one service at a time. An additional control installs both client IDs at once.

## Run on an emulator or test phone

1. Use a disposable, **single-user** Android 9 (API 28) or newer device. For example, create an AOSP Android 9 x86 or a current ARM64/x86_64 AVD in Android Studio and start it. No Google account, Play Services or hardware keyboard is needed. On a spare phone, enable Developer options, turn on USB debugging, connect the cable, unlock it and approve the computer's debugging prompt. Do not run this on a work profile or a device with existing P2 fixture packages.
2. Install a JDK (17 or 21), Python 3.8+, and the Android SDK on a Linux/macOS computer. In Android Studio's SDK Manager enable **Show Package Details** and install **Android SDK Platform 35**, **Android SDK Build-Tools 35.0.0** and **Android SDK Platform-Tools**. Or use the SDK command-line tools:
   ```sh
   sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"
   export ANDROID_HOME=/path/to/Android/sdk
   export PATH="$ANDROID_HOME/platform-tools:$PATH"
   ```
3. From the probe checkout, build with **new** fixture keys. The seven signed files are test variants of the same two small apps. No keys are read from Rivet, your SDK debug keystore, or your home directory. The temporary private keys are discarded automatically.
   ```sh
   cd probes/browser-phase0/p2
   python3 build.py --out out/apks
   python3 -B -m unittest -v test_receipts
   adb devices -l
   ```
4. Check the serial of the test device. Run the full matrix, then the separate coexistence control (replace the example serial):
   ```sh
   python3 -B run.py --apks out/apks --serial emulator-5554 --out out/p2-result.json
   python3 -B coexist.py --apks out/apks --serial emulator-5554 --out out/p2-coexist.json
   ```
   No app taps or production installations are needed. The runner installs only fixture APKs. It refuses pre-existing fixture IDs and additional Android users; during cleanup it uninstalls only test packages it installed. It does not clear logcat. Keep the JSON, including the final verdict. For another run use a fresh result path.
5. On a handset, disconnect it and turn off USB debugging after the run. A partial installation or interrupted run is **not a pass**. Use a fresh test emulator if a previous run left fixtures behind.

## What the seven trials mean

| Client and server | Android signature permission | Expected observation |
|---|---|---|
| Authorized package and trusted key | Granted | Binder returns a fresh matching pong. |
| **Same** package, wrong key | Denied | Android refuses the bind; no service event. |
| **Same** package, disposable Android debug key | Denied | Android refuses the bind; no service event. |
| Other package, independent key | Denied | Android refuses the bind; no service event. |
| Other package, **trusted** key | Granted | AIDL is reached; the service refuses this caller's UID. |
| Authorized client, server built with wrong certificate pin | Granted | Same service signer and package; the live AIDL check refuses the signer. |
| Authorized client, original server restored | Granted | A different fresh challenge succeeds. |

The coexistence control keeps the server, authorized client and same-key third-party variant installed **together**. Without replacing either client, the authorized UID must receive a fresh pong, and the different UID must reach the service and be refused. A missing authorized package cannot explain that rejection.

The wrong-pin variant changes only the expected *public* certificate. It does not relax the signature permission, change the service signer or expose a second unguarded endpoint. This control distinguishes checking a signer **in the Binder call** from relying entirely on the manifest. The service obtains the incoming UID in `heartbeat()` and checks `hasSigningCertificate(uid, SHA256, CERT_INPUT_SHA256)`, then requires the exact, non-shared UID of the designated client package. The client never supplies a package or UID as a credential.

Each client result is paired with the two independently read installed UIDs and a fresh 128-bit nonce. An accepted call needs both the exact reply and an independent service log line for that nonce. For app-level denial the service must log the precise reason. A missing service, timeout, generic exception, stale or extra response, or absent witness does not pass. The result stores only fixture records and OS build properties, not device serials or general logcat history. Platform binding denials are not attributed to the server's signer check.

Reference: [AIDL and IPC](https://developer.android.com/develop/background-work/services/aidl), [Binder.getCallingUid](https://developer.android.com/reference/android/os/Binder#getCallingUid()), [checking a UID's certificate](https://developer.android.com/reference/android/content/pm/PackageManager#hasSigningCertificate(int,%20byte[],%20int)), [signature permissions](https://developer.android.com/guide/topics/manifest/permission-element#plevel). This probe does not test production signing-key rotation, a real Rivet/companion integration, or other Android releases/OEM policies.

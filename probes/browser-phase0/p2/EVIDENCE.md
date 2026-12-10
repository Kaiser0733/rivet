# P2 result: PASS on Android 9 x86

**December 10, 2026.** The [seven-case matrix](android-28-matrix.json) passed **7/7** on real Android Binder in an official AOSP emulator. The [co-installed control](android-28-coinstalled.json) also passed **2/2**. These are Android IPC results, not host mocks or a physical-handset claim.

| Selected fixture | What Android and the service actually did |
|---|---|
| Trusted key, authorized package | Granted; UID 10068 got a matching fresh pong from service UID 10067. |
| Wrong key, same package | Denied at bind; no server record for this nonce. |
| Android debug key, same package | Denied at bind; no server record. |
| Independent key, different package | Denied at bind; no server record. |
| Same trusted key, different package | Granted at bind; service refused UID 10072 on the live AIDL call. |
| Trusted client, mispinned but otherwise identical service | Granted at bind; AIDL rejected UID 10073 explicitly for its **signer**. |
| Normal pin restored | UID 10074 got a new, matching pong from the original service UID. |

In the separate control both client IDs were installed at once and both held Android's signature permission. The service at UID 10075 received both live calls. The authorized UID 10076 got its matching pong; the other same-key UID 10077 was denied for identity. All nine trial nonces were distinct. The raw files pair the instrumentation reply with both installed UIDs and the service's own record, if the call reached it.

The service first checks the certificate of `Binder.getCallingUid()` inside each heartbeat. The expected package then narrows that trusted signer to the designated, non-shared UID; a name alone never authorizes a call. The wrong-pin server differs in its expected public certificate, not its manifest or its APK signer.

## Build and environment

- AOSP Android 9, API 28, x86, build `PSR1.180720.012`. Official `system-images;android-28;default;x86` revision 4, [image archive](https://dl.google.com/android/repository/sys-img/android/x86-28_r04.zip) SHA-256 `7c3615c55b64713fe56842a12fe6827d6792cb27a9f95f9fa3aee1ff1be47f16`.
- Android Emulator 37.3.10 (16970787), software CPU, headless. Android SDK Platform 35 revision 2, Build Tools 35.0.0, Platform Tools 37.0.3, OpenJDK 21. No handset or user account.
- Two fixture projects, seven signed APK variants, four disposable keypairs. Every APK verified with the expected public certificate and a v2 signature; sizes 12,689–12,691 bytes. The five client DEX payloads were byte-identical. The authorized and wrong-key same-ID clients had identical binary manifests. Both service variants had identical binary manifests and signing certificates, but different DEX. APK hashes/size/certificates are in the matrix receipt. Rebuilding creates fresh keys, so hashes will change.
- **13/13** host receipt and device-preflight tests passed. They do not substitute for the Android runs. Use the [build and device checklist](README.md) to reproduce them.

No production app, release signer, phone, newer Android/OEM, key rotation, cross-profile setup, real browser data or P6 privacy behavior was tested. This gate establishes the behavior of the isolated heartbeat fixture, not an audit of a future production companion.

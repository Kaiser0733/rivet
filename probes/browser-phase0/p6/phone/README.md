# Phone-only P6 bridge probe

[Start here (tap checklist)](START-HERE.txt). This ARM64 kit is for the same target Android phone, with no computer, USB, typing, model download, real account, API key or internet during the test. A finite deterministic stub replaces the inference model; the original P6 real-model kit remains historical and the original gate in [P6](../README.md) does not change. **A/B bridge observations are not a full P6 pass.**

## What the app actually witnesses

- Different dedicated APKs/UIDs and one disposable per-pair signer pinned in both APKs. The test and companion use a real explicit signed AIDL bridge. The signed launcher accepts only the pinned calling package and forwards the result to the browser. Only the runner icon is needed. No exported debug controls/shell bootstrap, no Rivet or P1 package/profile access.
- The runner requires Airplane mode on, Wi-Fi off and no Android network. A fixed loopback-only Java fixture serves the existing consented pages on 127.0.0.1:8765. Gecko's fake private witness is hosted separately at 127.0.0.2:18766. The probe permits only fixed scoped navigation and resources. None of these guards is a system-wide egress audit.
- Each attempt uses one fresh path, cookie and fake account. The origin witnesses the unauthenticated refusal and issues an uncached account marker after the human taps Sign in. Inside the apps, a run-bound digest of the actual rendered marker is compared in memory before consent; the digest, marker and login fields never appear in a receipt. Login and mixed UI buttons wait for real bridge negative controls. Signed-looking private links are not followed.
- On A, the stub parses the visible Fern row and Ready column, chooses current opaque refs, edits only the public label, then reads the current receipt after a real form POST. The independent origin must see 1 arrival and 1 accepted write, **Shelf 12 / Keep cool**, and match the fresh receipt returned by the stub. No test tool actions go directly to the website.
- On B, the stub edits the visible public field to Hold and selects the current Save. The companion holds the prepared Save before sending Gecko fire. The owner's taps revoke, release the original callback to the same last authorization gate, and hand back on a new trail view. During takeover the client uses a genuine prior harmless ref to test refusal; stale probes after handback use both the old epoch and the old handle with the new epoch. The stub identifies only the current south/day link and reads Elm. The independent origin counts 0 arrivals and 0 writes; account state must stay **Day shift / Keep cool**.
- The origin counts save requests at request-line receipt before body, auth or dedup checks. A separate account with a real socket login/save proves the same route still records a write (1/1). Only after real revocation/reset, unbind and rebind, an independent recorded write control and the bounded listener/handler drain are the counters final. An unknown dispatch, missing receipt or interrupted listener stays incomplete, not “did not submit.” Previous attempts are kept on-device.
- The companion compares in memory the observed serialized AIDL and Gecko-port traffic, actual stub input/output buffers and bounded origin request/response bytes. The screenshot-safe runner has only counts/fixed statements, not account/cookie/receipt strings or credentials. The result does not certify a real model/provider, OS-wide or isolated-child logs and crash sinks, system Recents/captures or any store outside the bounded probe evidence. A secure window and a fixed Binder capture refusal are not visual proof.

## Maintainer build and checks (not part of phone setup)

From this directory with JDK 21, Gradle 9.6, SDK 37.2 and build tools 36:

~~~sh
python3 build_pair.py --abi arm64-v8a --out /path/to/empty/directory
~~~

The wrapper provisions a paired disposable signing key, verifies both package identities and stock Gecko native library, checks v2 signatures and writes public hashes. The key is not shipped. Use x86_64 on a developer emulator. There is no release variant. Run the Java host tests and companion DOM checks before signing. A successful emulator can verify the actual AIDL/Gecko workflow but not the owner’s Android hardware or OEM privacy behavior.

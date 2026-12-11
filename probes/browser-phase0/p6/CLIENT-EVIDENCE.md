# P6 client and host evidence

**Target handset: 0/2 verified. No P6 safety PASS.** Nothing here changes the real Rivet app or P1. The exact protocol and limitations are in [the handset kit](PHONE-KIT.md).

## Android pair

The ARM64 kit was built with Java 21, Gradle 9.6.0, AGP 9.5.3, SDK 37.2 and build tools 36.0.0. Gradle finished 95 actionable tasks (27 executed, 68 up to date). On each APK, `apksigner verify --verbose --print-certs` verified v2 and the same temporary pinned signer; `aapt2 dump badging` verified its distinct P6-only package and non-debuggable build. The companion contains the ARM64 `libxul.so`. Both builds share the same AIDL. The private key was destroyed after signing.

| Artifact | Size (bytes) | SHA-256 |
|---|---:|---|
| companion.apk | 213081435 | d8e65f5eaabfd116377a9a687b12a6db369f0a1a94728489ced71c29a98bebf2 |
| client.apk | 50312 | 6b7ae06eea4aa048ccbd3b0d333d36aa385bb91faadd25a589d3644630f7582d |
| Each APK signer certificate | | 9d4a181774cc1c61fd2f22a0c01fb3e66e6581e1fa52e965f7986982f44ce555 |

Unmodified GeckoView: **162.0.20261204170453**, build ID **20261204170453**. The embedded buildconfig identifies Mozilla’s [exact Firefox source revision](https://github.com/mozilla-firefox/firefox/commit/28eab01ab96ba4885f9f693a946bf027b7d15658); its `about:license` and AndroidX notices remain in the APK. Probe source is covered by the repository license. Weights are not bundled; the local model and runner have their own [pinned sources and notices](model/OFFLINE_MODEL.md).

## What was checked

`python3 -m unittest discover -s tests -v` on the host passed **25/25**. Tests use real loopback HTTP where relevant: unauthenticated refusal, new authenticated marker, account isolation, safe fixture HTML, independently minted receipt after one POST, repeat/rejected/wrong-host/unknown-method arrivals, a late arrival after seal, a distinct-account write control, whole-token model receipt matching, exact raw witness buffers, terminal sequence continuity, a missing/incomplete or contrary origin record, a confirmed visible recents card, and safeguards against clearing the wrong APK.

The client validates the companion package and pin, binds explicitly, and sends every model-selected action through real AIDL. Its two manual diagnostic probes are separately counted. The Android foreground notification is fixed text; it never includes page data. The loopback model sees no account, epoch or URL. The final origin ledger takes precedence over earlier app evidence. Actual handset results, device-specific secure-surface behavior and full diagnostics are **not** claimed by these host checks.

The signed APKs did not change for the host-only local-model follow-up. See [actual decision and independent-origin records](evidence/model/README.md).

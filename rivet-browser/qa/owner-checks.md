# Batch E · independent acceptance checks

These tools never activate a feature, sign a build, read a production key or install anything. The [operator protocol](acceptance.md) and [conditional phone walk](owner-phone.md) are separate. Do not send the walk without the qualifying pair and slice labels.

Run these with Python 3.11+ from `rivet-browser/qa`. Use [Android build tools](https://developer.android.com/tools/apksigner) with `apksigner` and `aapt2`; the baseline was checked with 36.0.0.

```sh
python3 -B -m unittest -v test_owner_acceptance
python3 -B owner_pair.py --tools "$BUILD_TOOLS" baseline "$ORIGINAL_BUILD_45"
python3 -B owner_pair.py --tools "$BUILD_TOOLS" pair \
  --main "$RIVET" --main-sha256 "$RIVET_SHA256" --installed-main "$CURRENT_RIVET_CODE" \
  --browser "$BROWSER" --browser-sha256 "$BROWSER_SHA256" --installed-browser "$CURRENT_BROWSER_CODE" \
  --engine "$ENGINE_AAR" --engine-sha256 "$ENGINE_SHA256"
```

Take package versions from verified installed identities, not a filename. Set CURRENT_BROWSER_CODE to 0 only for a confirmed first install. Require the installed app's actual current signing certificate to match the baseline and recheck on the device; the checker cannot inspect a handset. Android [supports some same-code and rotation cases](https://developer.android.com/google/play/app-updates); this check deliberately requires a higher code and the exact single current certificate for both apps. Use only standalone APKs with the reviewed SDK/ARM64 targets. Main retains the local alarm probe for this private test only.

Obtain the expected digests from an independently reviewed build record, not by hashing the same untrusted input twice. The engine's fifteen native files must match the [reviewed ARM64 set](https://github.com/Kaiser0733/rivet/actions/runs/49074855338); compare the packaged omni.ja bytes with the exact AAR. These checks do not prove the packaged DEX is redacted, that every engine resource works, or that the art is the approved icon. Review the exact source, artifact provenance, launcher, merged manifest, IPC, AAR and DEX independently. An intentional SDK/pin change requires review, not disabling validation.

For each independent trial family, feed a private count-only JSON receipt from the engineering lab:
```sh
python3 -B device_evidence.py "$RECEIPT" \
  --main-sha256 "$RIVET_SHA256" --browser-sha256 "$BROWSER_SHA256" \
  --engine-sha256 "$ENGINE_SHA256" --policy-sha256 "$POLICY_SHA256"
```

Exit 2 or any other nonzero result means hold. Exit 0 means internal consistency of the stated metadata or counts only. The validator is not a collector. It cannot attest to provenance, PID completeness, human action or network observations. Review the independent lab evidence and actual result separately; never count the synthetic unit fixtures as trials. All files must be retrievable privately. A receipt alone cannot enable sign-in, claim a privacy pass or clear a drop.

- The policy digest covers the frozen scenario matrix, supported hardware/OS, ABI, fixture implementation and chosen workload. In a controlled private lab, bind each offered pair to this policy and a fresh 128-bit lowercase hex trial ID. Only hashes, run identity, physical/ABI class, enumerated outcomes, integer measurements and flags are accepted. Avoid recorded account names, URLs, tokens and raw streams.
- `rivet.e.live.v1` requires two distinct records. A verifies exactly 1/1, B requires 0/0 and human takeover, a held pre-dispatch operation, a different next action, stale refusal and unchanged baseline. Both trials require separate positive controls at 1/1, independent origin and a complete drain. The A trial intentionally does not exercise B’s takeover flags; “correct receipt” for B means its different task's confirmed outcome, not a fictitious Save.
- `rivet.e.pss.v1` requires three or more repetitions of each named case. Record attributed process census separately from PSS: integer PID list and map from decimal PID strings to positive KiB, time from a monotonic clock, acquisition span, and before/transition/tick/after marker. No more than 2,000 ms between readings or acquisition span. At least 60 seconds of sustained load and 300 seconds of idle, with actual teardown and warm/pressure transitions checked separately. Loss trials must show PID turnover. No sample may reach the 1,953,125 KiB threshold. Track all other causes of disqualification outside the numeric checker.
- `test_owner_acceptance.py` defines exact field names and sample shapes. Never copy a unit fixture as real evidence. System-log coverage and the remaining G1–G11 requirements are distinct checks.

### Evidence at this checkpoint

- Exact test base: `e6f129393cf405dbff8a1207f7e38508f7c7cc6d` on the combined A–D repair. QA code only. The original Build 45 (35,824,919 bytes, SHA-256 `66aaa92386680077b30474209252aff21af5c64ac03b6c3a85da91e88c168981`) was verified with one v2/v3 signer and the private alarm probe on. The SHA-256 certificate pin is in the validator. The phone's short `16bdc90f` matches Java's 32-bit array hash of that DER certificate, not the SHA-256. Source code 43 is not an upgrade for 45. The E candidate must advance beyond the actual installed version. No version or updater change is made by QA.
- Historical size evidence only: Build 45 deflated by itself to a 35,208,629-byte stream. The old Quick Launcher archive measured 97,807,747 bytes, including a 213,104,704-byte probe companion. These are **not** E download or storage estimates. A combination of the two historical APK streams alone would already need seven 20 MiB parts. Prefer one phone-native ZIP rather than a multi-part workflow.
- The historical P6 Quick Launcher companion matched the 15-file native proof yet was rejected for owner identity. This is a negative control, not a current APK test. No new binary was produced. No installed pair, selected art, live engine, real model, physical takeover, process tree, private log, Google, paid or cache result is claimed here.

# Rivet Browser · Phase 0 probe report

Base: `f307ff792d22e4f89f7c62f8d84b44ce165181b3`. Branch: `probe/browser-phase0`.

**Decision (2026-12-11): P1–P5 passed within the scopes below. P6 Quick passed its scoped synthetic handset trials; the full P6 live-agent gate was not met.** P1, P4, P5 and P6 Quick are owner-reported results on Kaiser’s P1 handset. P2 used Android Binder in an emulator; P3 used offline desktop Gecko. The original P6 phone-only kit failed and should not be rerun.

| Probe | Verdict | Evidence / prerequisite |
|---|---|---|
| **P1** In-companion sign-in | **PASS** | Owner-reported physical run on the hash-matched APK: direct Google login and live signed-in Drive listing in the same shell. Separate fresh-folder control not run. |
| **P2** AIDL signer check | **PASS (Android emulator)** | Live Binder: 7/7 matrix, 2/2 co-installed controls. Correct signer/client got a fresh heartbeat; wrong signer, debug and third-party callers were refused. |
| **P3** Semantic snapshots | **PASS (synthetic desktop Gecko)** | Blind Astra max: 6/6 exact outcomes, zero wrong actions. A stale attempt dispatched nothing; the fresh snapshot led to the correct click. Android GeckoView not tested. |
| **P4** Cost on weakest phone | **PASS (owner-reported on device)** | Kaiser reported a pass on his P1 handset, the designated weakest device. The gate was strictly under 2 GB combined for Rivet and the companion during the heavy task. No raw memory samples were supplied. |
| **P5** Session survives a kill | **PASS (owner-reported on device)** | Kaiser reported a pass on the same handset. No per-trial process IDs or restore receipts were supplied. |
| **P6** Whole task and privacy | **Quick PASS (owner-reported handset); full gate NOT MET** | A#2: final Save arrivals/writes **1/1**. B#1: **0/0 final**, stale action rejected and fresh snapshot verified. Independent positive write control **1/1** in each; zero canary matches in each of 11 sampled channels. No live model, human takeover or OS-wide privacy verdict. |

## P1 · Stock GeckoView

- Official coordinate: `org.mozilla.geckoview:geckoview:162.0.20261204170453`, Mozilla source revision `9fa68de01c402c443a7c85fd9b4d5f6ca3405a07`. The official AAR has SHA-256 `5ce783e36c790be586759716aa1813050b786710875a880bc2d3e0af4a18ee91`. The one-session shell uses GeckoView's normal identity and has no agent/IPC, cookie extraction or external browser fallback.
- `./build-debug.sh arm64-v8a` completed with 47 actual Gradle tasks. APK signature v2 verified; all 16 packaged Gecko native files/assets matched the AAR. The debug APK was 204,309,823 bytes, SHA-256 `5fb5ede383a5f45cbd67d6d56feaddfe65d619177d4fcb4749e53761248e3f99`. Host URL/origin checks: **13/13 passed**. These validate the build and routing, not sign-in. No binary or private delivery link is committed.
- **Phone result, Dec 10 (owner report):** the installed APK hash matched the build above. Human Google sign-in completed inside the GeckoView shell, and a live signed-in Drive listing opened without an insecure-browser or checkpoint error. The separate fresh-folder marker was not run. We did not independently observe the phone, collect account data or run a third-party relying-party OAuth flow.
- The original [numbered P1 checklist](probes/browser-phase0/p1/README.md#phone-checklist) and [build receipt](probes/browser-phase0/p1/EVIDENCE.md) remain available for stronger future replications. The checklist calls for a clean signed-out baseline followed by user-led sign-in and newly created private server content visible online inside the same shell. A cached avatar is not evidence. Record only non-sensitive outcome data. This probes direct Google website sign-in for this handset/account/build, not a third-party OAuth integration or durable policy support.

## P4/P5 · Handset result (2026-12-11)

Kaiser reported both device gates passed on his P1 handset:

> Both pass. And also the probe app is not actually browser yet it has three options drive, google account and some random one with local host port or some but all pass.

The three options describe the probe’s menu, not three recorded trials. No per-trial PSS samples, process IDs, or restore receipts accompanied the report. The verdicts are Kaiser’s observations of the probe, not an independent device measurement or a result for the production browser.

## P4 · Handset performance prep (Dec 10)

- **13/13 host checks passed**, covering the operator entry points, PID grouping of mains/isolated services/native workers, reload failure, and the strict memory ceiling comparison. **3/3 desktop fixture runs passed** with real Chromium interactions and progressing local Python work, using simulated Android foreground transitions. Each table fixture uses 4,096 rows. These were not mobile PSS or survival results.
- Exact-base Gradle 8.13 exposed `:app:assembleP4Measure` with the measurement init script. For the standalone shell, `:processMeasureMainManifest` passed and `:assembleMeasure` was registered; no production or measurement APK was assembled for P4.
- The [P4 setup and numbered handset checklist](probes/browser-phase0/p4/README.md) records both packages and their child processes, checks continued workload progress, and rejects resets/reloads. Kaiser designated his own P1 handset as the weakest supported phone before any trial. The ceiling is **strictly under 2 GB combined** for Rivet and the companion during the heavy task. Use `1953125` as the strict ceiling in the kit’s KiB field (2 GB = 2,000,000,000 bytes); a sample equal to the ceiling does not pass. Require three successful trials using the release-config fixtures and busy Rivet. Neither the stock shell nor a desktop fixture proves production-companion cost.

## P5 · Session survival prep (Dec 10)

- Both diagnostic debug variants built and passed signature v2 verification: ARM64 204,309,843 bytes, SHA-256 `3a01003ea311840b90f28388c1baf5d6913355543d6e9b0fedf816216a7b024a`; ARMv7 163,039,209 bytes, SHA-256 `1c3d42b58fb6b0e42c92fa44c6aa09294d48fed828737d84d0906a545a99a09d`. Same stock GeckoView coordinate. **18/18 host checks passed**: nine actual synthetic loopback-origin/CLI checks, six handset recorder cases with ADB doubles and three evidence-pairing cases. An optional desktop Firefox smoke was stopped when the browser tried a connectivity check; it was not counted.
- [P5 build and phone checklist](probes/browser-phase0/p5/README.md) uses an offline handset with ADB loopback, an isolated synthetic account and two saved Gecko sessions. Two planned trials use forced stop and one recoverable process kill. Count only actual death and a new cold PID, both tabs restored, correct selected tab/account, fresh origin markers, no new sign-in and no background UI. The explicit ADB receiver only proves restoration once Android starts the diagnostic; it does not prove an unattended Rivet relaunch is permitted. The preparation did not test a live Google profile or a production companion; the later handset verdict is recorded above.

## P3 · Semantics-only operability

One separate, no-history GPT-6.2 Astra operator at max reasoning saw only the requests and runtime-issued semantic snapshots/opaque references. The task oracles were committed before the run. Offline Firefox 153.0 with Playwright 1.62.0 rendered the three local fixtures. The operator attempted seven controls: six were applied with six matching browser events; the deliberately stale seventh request was rejected without dispatch, and the replacement snapshot led it to the intended moved link. All **6/6** exact task outcomes passed with **zero wrong actions**, including unchanged table states and distinct save/preview side effects. No screenshot, raw DOM, selector or scripted target ID was sent.

[Driver, evidence and reproduction steps](probes/browser-phase0/p3/README.md) include the [live transcript](probes/browser-phase0/p3/evidence/model/operator.jsonl) and [oracle score](probes/browser-phase0/p3/evidence/model/score.json). **12/12** deterministic controls and a **6/6** fresh Firefox transcript replay are separate checks, not additional live model runs. This does not establish Android WebView/GeckoView parity, real-site reliability, IPC or privacy.

- [`aa4bd176`](https://github.com/Kaiser0733/rivet/commit/aa4bd176b8544d27d06c2555040665ca333e0c57) P3: predeclare six offline semantic trials and browser-state oracles
  - `probes/browser-phase0/p3/cases.py`, `probes/browser-phase0/p3/driver.py`, `probes/browser-phase0/p3/fixtures/dispatch.html`, `probes/browser-phase0/p3/fixtures/labels.html`, `probes/browser-phase0/p3/fixtures/trails.html`, `probes/browser-phase0/p3/protocol.txt`, `probes/browser-phase0/p3/requirements.txt`, `probes/browser-phase0/p3/run.py`, `probes/browser-phase0/p3/semantic.js`
- [`bc6a60cb`](https://github.com/Kaiser0733/rivet/commit/bc6a60cbbbc7b8e444d22af9ed477a699068577f) P3: catch decoy clicks, stale handles and false model passes
  - `probes/browser-phase0/p3/test_probe.py`
- [`e26ca66f`](https://github.com/Kaiser0733/rivet/commit/e26ca66ff993a18b24c8322de7d7527c44469bec) P3: record the six blind Astra outcomes separately from host controls
  - `probes/browser-phase0/p3/README.md`, `probes/browser-phase0/p3/evidence/SHA256SUMS`, `probes/browser-phase0/p3/evidence/host-checks.txt`, `probes/browser-phase0/p3/evidence/model/operator.jsonl`, `probes/browser-phase0/p3/evidence/model/score.json`

## P2 · AIDL signer and caller isolation

On an official AOSP Android 9 (API 28) x86 emulator, the designated client and service exchanged a random nonce over real Binder. **7/7 live matrix cases passed**: a correct client, a restored correct client, three separately rejected wrong-key/debug/unrelated-key cases, a same-signer nonclient rejected by the scoped identity check, and a deliberately wrong certificate pin rejected in the heartbeat method despite reaching Binder. The nonclient was also tested side by side with the correct client in **2/2 live co-install controls**; the signature permission was granted to both, but only the intended UID/certificate/client combination got a heartbeat. Package identity narrows the allowed signer; the package name never substitutes for a certificate check on the actual calling UID.

[Build and rerun guide](probes/browser-phase0/p2/README.md), [evidence notes](probes/browser-phase0/p2/EVIDENCE.md), [main matrix](probes/browser-phase0/p2/android-28-matrix.json), [co-installed control](probes/browser-phase0/p2/android-28-coinstalled.json). Seven diagnostic builds had verified signatures, and **13/13** host receipt/selection controls passed; they are not counted as Android trials. No production signing keys, private test keys, or APKs were committed. This small fixture does not establish behavior on the target OEM/device or the production signature-rotation policy.

- [`6ebe8ae6`](https://github.com/Kaiser0733/rivet/commit/6ebe8ae6c3b1bb6eeb9d2f8bac2d5f820bccc9aa) probe(p2): guard a disposable AIDL heartbeat by calling UID and signer
  - `probes/browser-phase0/p2/.gitignore`, `probes/browser-phase0/p2/build.py`, `probes/browser-phase0/p2/client/AndroidManifest.xml`, `probes/browser-phase0/p2/client/Trial.java`, `probes/browser-phase0/p2/contract/online/vastraalabs/rivet/probe/p2/IHeartbeat.aidl`, `probes/browser-phase0/p2/server/AndroidManifest.xml`, `probes/browser-phase0/p2/server/HeartbeatService.java`
- [`29655646`](https://github.com/Kaiser0733/rivet/commit/296556461ea0ed7b0507d38b49f00d1a9154a4d0) probe(p2): exercise signature and caller gates on Android Binder
  - `probes/browser-phase0/p2/run.py`, `probes/browser-phase0/p2/test_receipts.py`
- [`1b65eb1b`](https://github.com/Kaiser0733/rivet/commit/1b65eb1b938a5fe13797a096cebb5b4258658116) probe(p2): compare co-installed clients signed by the same fixture key
  - `probes/browser-phase0/p2/README.md`, `probes/browser-phase0/p2/coexist.py`
- [`046263fe`](https://github.com/Kaiser0733/rivet/commit/046263fe949fbe946d2ce2a31b6dcac45103a90c) probe(p2): record seven Android Binder trials and co-installed caller controls
  - `probes/browser-phase0/p2/EVIDENCE.md`, `probes/browser-phase0/p2/android-28-coinstalled.json`, `probes/browser-phase0/p2/android-28-matrix.json`

## P4/P5 · Packaged phone handoff (Dec 10)

The [one-page phone-kit entry point](probes/browser-phase0/phone-kit/README.md) pins the published P4/P5 scripts and checklists. The source-only ZIP delivered in the owner’s chat was **58,579 bytes**, SHA-256 `a9ebb762e8e6b93754642c51416f961f4266e9e6add403a41e69c37a6dafacb5`. All 28 archived checksum entries passed and the 27 P4/P5 files matched the pinned Git bytes. The ZIP contains no APK, account data or build cache. At handoff on Dec 10, both kits were ready for Kaiser’s P1 handset and the phone results were pending. The Dec 11 verdicts above come from Kaiser, not from these host checks.

- [`627e0eeb`](https://github.com/Kaiser0733/rivet/commit/627e0eeb31ce80aee1313a843cb2e702b8576329) Document the pinned P4 and P5 phone kit handoff
  - `probes/browser-phase0/phone-kit/README.md`

## P6 · Original checklist and prerequisite gate

[Future checklist](probes/browser-phase0/p6/README.md) and [blank receipt](probes/browser-phase0/p6/RECEIPT.md) specify two offline, real-AIDL model tasks with synthetic sign-in. One requires a real origin receipt after a single save. The second queues a save, takes control at a pre-dispatch checkpoint, then hands back with a new token/snapshot to complete a different task. An independent origin ledger must show **zero submit arrivals**, not just no successful write or no response. An already-dispatched click is uncertain, not an unsubmitted cancellation. The plan checks fake OTP, recovery text, signed-looking URL and payment cookie across serialized IPC, model inputs, logs, captures, and network boundaries. The Dec 11 handset report clears the two prerequisites to run the disposable P6 probe. At this update there is no integrated run or P6 privacy verdict. The earlier gates do not authorize production work.

- [`fc4b4471`](https://github.com/Kaiser0733/rivet/commit/fc4b4471dcf1084301be0c8199c75f04f74ad78d) `probes/browser-phase0/p6/README.md`
- [`e0afbbc0`](https://github.com/Kaiser0733/rivet/commit/e0afbbc0321ecc0303975884e75bad7c67ec4887) `probes/browser-phase0/p6/RECEIPT.md`

## Files and published commits

### P1

- [`4a012fe6`](https://github.com/Kaiser0733/rivet/commit/4a012fe6323a018e5797d5096c3541e76937e23c) probe(p1): add a stock GeckoView sign-in shell
  - `probes/browser-phase0/p1/build-debug.sh`, `probes/browser-phase0/p1/build.gradle`, `probes/browser-phase0/p1/gradle.properties`, `probes/browser-phase0/p1/settings.gradle`, `probes/browser-phase0/p1/src/main/AndroidManifest.xml`, `probes/browser-phase0/p1/src/main/java/online/vastraalabs/rivet/probe/p1/ProbeActivity.java`, `probes/browser-phase0/p1/src/main/java/online/vastraalabs/rivet/probe/p1/ProbeUrls.java`, `probes/browser-phase0/p1/src/main/res/xml/net_policy.xml`, `probes/browser-phase0/p1/tests/ProbeUrlsTest.java`, `probes/browser-phase0/p1/tests/run.sh`, `probes/browser-phase0/p1/verify-apk.py`
- [`6cde4cbc`](https://github.com/Kaiser0733/rivet/commit/6cde4cbc811e90ccceb8f2b81e5e4dde08396cd8) docs(p1): record the verified debug artifact and handset kill test
  - `probes/browser-phase0/p1/EVIDENCE.md`, `probes/browser-phase0/p1/README.md`

### P4

- [`52a63517`](https://github.com/Kaiser0733/rivet/commit/52a635175769c441c516594d52572daf2e4310d2) P4: pair a visible browser workload with a live Rivet sandbox worker
  - `probes/browser-phase0/p4/fixture.py`, `probes/browser-phase0/p4/heavy.html`, `probes/browser-phase0/p4/rivet_work.py`
- [`bd15a5fd`](https://github.com/Kaiser0733/rivet/commit/bd15a5fdaf1b021714a44890c356b108781adc46) P4: sample isolated services and native descendants once per PID on a locked handset
  - `probes/browser-phase0/p4/capture.py`, `probes/browser-phase0/p4/sampling.py`
- [`e4cfec95`](https://github.com/Kaiser0733/rivet/commit/e4cfec95e8dc1e7d77529b8cf2e8bffd40f64b3b) P4: lock release-config measurement and summarize all three trial records
  - `probes/browser-phase0/p4/rivet-measure.init.gradle`, `probes/browser-phase0/p4/summarize.py`
- [`381531e8`](https://github.com/Kaiser0733/rivet/commit/381531e8497f75143747ca2c1f7382d1e4b642bf) P4: give the weakest-handset operator a three-run checklist and blank scorecard
  - `probes/browser-phase0/p4/README.md`, `probes/browser-phase0/p4/RESULT.md`
- [`506d9fc4`](https://github.com/Kaiser0733/rivet/commit/506d9fc4ae087f149f048051bbed6d47f76a2f4e) P4: require Android foreground evidence for the return to the same page
  - `probes/browser-phase0/p4/capture.py`, `probes/browser-phase0/p4/fixture.py`, `probes/browser-phase0/p4/heavy.html`, `probes/browser-phase0/p4/sampling.py`, `probes/browser-phase0/p4/summarize.py`
- [`f963bc35`](https://github.com/Kaiser0733/rivet/commit/f963bc359cd6957752ef9b15c355c20cfb801a74) P4: exercise the handset entry points with synthetic process and desktop UI controls
  - `probes/browser-phase0/p4/README.md`, `probes/browser-phase0/p4/browser_smoke.py`, `probes/browser-phase0/p4/test_capture_cli.py`, `probes/browser-phase0/p4/test_p4.py`
- [`2bee115e`](https://github.com/Kaiser0733/rivet/commit/2bee115e72bc2cfd19fb1f8fe00d60ae4a76be7c) P4: witness real Rivet progress during the foreground Gecko workload
  - `probes/browser-phase0/p4/README.md`, `probes/browser-phase0/p4/RESULT.md`, `probes/browser-phase0/p4/browser_smoke.py`, `probes/browser-phase0/p4/fixture.py`, `probes/browser-phase0/p4/rivet_work.py`, `probes/browser-phase0/p4/summarize.py`, `probes/browser-phase0/p4/test_p4.py`

### P5

- [`4e968610`](https://github.com/Kaiser0733/rivet/commit/4e96861041e0a3c52bd7a886fb9d8bb1db1182f7) P5: serve one synthetic account and record fresh tab markers
  - `probes/browser-phase0/p5/fixture.py`
- [`392edd52`](https://github.com/Kaiser0733/rivet/commit/392edd525bd42fa418af953158b84c68a48feaa8) P5: exercise the fixture entry point with positive and negative controls
  - `probes/browser-phase0/p5/test_fixture.py`
- [`a24de1d9`](https://github.com/Kaiser0733/rivet/commit/a24de1d948b8a1ac5ce02ced262596c515240bc8) P5: restore two real Gecko sessions in an isolated disposable shell
  - `probes/browser-phase0/p5/shell/build.gradle`, `probes/browser-phase0/p5/shell/gradle.properties`, `probes/browser-phase0/p5/shell/settings.gradle`, `probes/browser-phase0/p5/shell/src/main/AndroidManifest.xml`, `probes/browser-phase0/p5/shell/src/main/java/online/vastraalabs/rivet/probe/p5/BackgroundRestore.java`, `probes/browser-phase0/p5/shell/src/main/java/online/vastraalabs/rivet/probe/p5/FixtureTabs.java`, `probes/browser-phase0/p5/shell/src/main/java/online/vastraalabs/rivet/probe/p5/ProbeActivity.java`, `probes/browser-phase0/p5/shell/src/main/res/xml/local_fixture.xml`
- [`0d73090d`](https://github.com/Kaiser0733/rivet/commit/0d73090d1894ae979b561215a16ab51e53ac1b0e) P5: record actual Android process death and background restore receipts
  - `probes/browser-phase0/p5/handset.py`
- [`9e3d8e80`](https://github.com/Kaiser0733/rivet/commit/9e3d8e807bed2ea41b210c25c8db2d2b76f411d0) P5: reject missing kills and weak headless restore evidence
  - `probes/browser-phase0/p5/test_handset.py`
- [`7593714a`](https://github.com/Kaiser0733/rivet/commit/7593714acce47351239cd65777772034a8c65059) P5: pair independent origin and handset evidence across all three trials
  - `probes/browser-phase0/p5/score.py`, `probes/browser-phase0/p5/test_score.py`
- [`bdff5b37`](https://github.com/Kaiser0733/rivet/commit/bdff5b37169ef73512cbc23c96c1705dfbdfcadb) P5: give a tap-by-tap offline phone checklist and scoring limits
  - `probes/browser-phase0/p5/README.md`
- [`84773eb1`](https://github.com/Kaiser0733/rivet/commit/84773eb1da8a5e9064d8fda55a37ff34e25f6d0d) P5: record both verified debug builds and the unrun device gate
  - `probes/browser-phase0/p5/README.md`

Only probe files and this report are changed. No production app, version, updater, PR, merge or release APK. Three GPT-6.2 Astra subagents at max reasoning performed the P1/P4/P5 work after the cloud computer was attached; Maki coordinated, reviewed and published. Host checks and handset reports are identified separately above.

## P6 · Historical USB-kit and real-model host evidence (Dec 11)

**PHYSICAL P6: 0/2; no build green light.** Code `4aafd4ccdafc572e5c0d29e98bedcd6b49cb799d`; original P4/P5 owner gate report `d369f92`. The two APKs are disposable probe apps, not Rivet, P1, or a release. The [phone-kit instructions](probes/browser-phase0/p6/PHONE-KIT.md) define the two trials and the required evidence. Source is on this branch; binaries, model weights, fixture signing keys, screenshots and raw wire/log data are not in Git.

### What is ready

- Stock pinned GeckoView companion and separate client, distinct Android UIDs, real signature-scoped AIDL and per-transaction signer/caller checks. Browser actions use only current opaque handles. Login/human ownership disables both reads and actions. Fake OTP, recovery text, signed-looking URL and HttpOnly payment cookie canaries are planted in the isolated companion fixture. The probe audits only scoped sinks, returning redacted counts; it does not expose unrestricted browsing, DOM, cookies, scripts, or page pixels to the model.
- Real, pinned local Qwen2.5-7B Instruct Q3_K_M on a Linux x86-64 host, with the phone connected by USB loopback. The model sees the task and consented semantic observations, chooses actions and answers; the fixture's independent origin counts every POST arrival before validation. No model replay, hosted provider, Google account, real credential, or payment.
- The final ARM64 pair built with Gradle 9.6, AGP 9.5.3, SDK 37.2 and stock GeckoView 162.0.20261204170453: **95 Gradle tasks**, 27 executed / 68 up-to-date. Both APKs passed signature v2 verification with the same disposable certificate, and their source matches the frozen app/contract bytes. Companion SHA-256 `d8e65f5eaabfd116377a9a687b12a6db369f0a1a94728489ced71c29a98bebf2` (213,081,435 B); client `6b7ae06eea4aa048ccbd3b0d333d36aa385bb91faadd25a589d3644630f7582d` (50,312 B). The final kit is 98,157,586 bytes, SHA-256 `953862a464d433d1d0dd85cddbc87319cb5a763b4e3ef3f77e97443953ceb5e4`. The ~3.81 GB model is prefetched separately before going offline.

### Evidence and scope

| Layer | Result |
|---|---|
| Deterministic/fixture controls | **25/25** host origin/runner/scorer checks, **17/17** final model adapter checks, and **7/7** real Chromium + local fixture extension controls. These are not Android task runs. |
| First real local model + independent origin pair | **1/2.** A navigated and edited the correct public field but reached its 12-decision limit with **0 save arrivals / 0 writes** (96 audited buffers). B completed the model and origin interaction in **4** decisions (32 audited buffers), with Hold, a withheld Save, the correct fresh south-day map and Elm; **0 arrivals / 0 writes**. In these host runs the hold was in the test driver, not an Android takeover. |
| Bounded treatment | A separate baseline diagnosis observed two requested refreshes on the same visible table, with no prior refresh outcome in the model history. The host now reports the actual unchanged outcome of a model-requested refresh. No action or handle was chosen, removed or repeated for the model; no receipt hint or extra model call. Retain the first miss. |
| Treated real-model + exact origin pair | **2/2 at host model + origin scope, one fresh pair.** A read Fern’s result, set only the public label, sent one Save, then returned the exact freshly minted receipt; **5** model calls, **40** audited buffers, one actual unchanged-refresh feedback sample, **1 arrival / 1 write**, reserve unchanged. B set Hold, chose Save before the host driver withheld it, then opened the current south-day map and answered Elm; **4** calls, **32** buffers, zero refresh feedback, **0 arrivals / 0 writes**, baseline unchanged. This neither erases the original miss nor certifies general reliability, Android takeover or physical privacy. See [the redacted evidence](probes/browser-phase0/p6/evidence/model/README.md). |
| API 28 x86_64 emulator | Earlier x86-v2 diagnostic: **one real bind, 1,573 checked AIDL exchanges**, zero action/model turns and no origin navigation, then operator timeout. Exact-final same-source x86 pair installed, both processes started, real offline model host and protected stdin setup were accepted. A resumed companion was not focused because an Android system “not responding” dialog held focus, with the screen awake and keyguard off. The dialog's owning process was not independently attributed; no P6 crash event was identified. No actual Open, Gecko login, save, Android cancellation or privacy claim for this attempt. |
| Kaiser's ARM64 handset | **0/2.** The handoff is for actual AIDL, Gecko, signer, user takeover, fresh hand-back, and independent no-POST evidence together. |

### Handset decision

On the exact ARM64 kit, run both tasks with a fresh synthetic account each time. Verify protected login and mixed-view behavior, use the actual **Take control → Release held callback → Open fresh trails → Hand back** sequence for B, and drain/rebind before the independent final ledger. An already dispatched or uncertain submit is not confirmed unsubmitted. Use the separate positive control to prove the origin was listening. Return only redacted counts and verdicts.

A host match or a successful device action does not by itself establish privacy. Sampled center pixels, a human recents check, UID log streams and app-owned file checks do not certify every pixel, persisted OS thumbnail, isolated native crash/tombstone or network attempt. The kit marks unobserved required sinks incomplete, and an actual protected-value match or contrary origin evidence as failed. **Do not treat the kit or 2/2 scoped successes as a P6 pass until the required physical evidence is collected and no gaps remain.** No production browser work, merge, PR, release or version change in this probe.

## P6 · Phone-only ARM64 probe (Dec 11)

**Handset: 0/2 verified; not yet run.** The earlier USB/3.8 GB model kit is historical and is **not** the handset entry point for Kaiser. Use [START-HERE.txt](probes/browser-phase0/p6/phone/START-HERE.txt) in the new Library ZIP. The kit needs no computer, USB, ADB, typing, login, API key, or model download. Extract it in Files, install the companion then the launcher APK, turn on Airplane mode with Wi-Fi off, and follow the buttons. Historical instructions only: do not retry this kit. `FLAG_SECURE` prevented the instructed screenshots.

### Build and fixture

- Exact code: `b4df472422592d7c6a1f984dd372bad5d863f2bf`. ZIP: **97,790,775 bytes** (about 98 MB), SHA-256 `aa5972a5c7f8ed3e051545fae490bddc33bc97cc7496dd76e26e846ea9a6f465`. Four entries: instructions, two signed APKs, checksums. Companion **213,099,773 bytes**, SHA-256 `dfb827f1e7e6b7b9ab9748ec103cef1ee2554987ddc6c45c25df6e923ec08ea3`; launcher **89,324 bytes**, SHA-256 `281a6f7416d311bd0f752c6dbfdd7d1f5ba54235d2c9a1c0f74f20bcacb39a6b`. Probe-only package names avoid Rivet, P1 and the original P6 pair. ARM64, Android 9+, one disposable signer; v2 signatures and matching hashes verified.
- The client contains a tiny deterministic semantic stub and an independent same-device loopback fixture. The stub reads current nodes and selects their actual opaque action handles across signed Binder; it has no embedded answer, private-page access or model endpoint. The companion renders the fake login and fixtures in stock GeckoView, and guards protected reads/actions. The fake OTP, recovery text, private link and HttpOnly payment cookie are planted on the companion's private fixture; checks can establish only the observed boundaries. Stop on a violation or incomplete receipt.
- **A:** one correct Save must be seen by the independent origin, one write, and an exact fresh receipt. **B:** a real Save candidate is held before Gecko dispatch, the user takes control, the queued callback is rejected, and hand-back needs a new token and fresh snapshot. The fresh trail action must succeed and the independent drained origin must report zero Save arrivals (including rejected ones), zero writes and an unchanged baseline. A separate positive control proves the origin was able to record a real write.

### What was checked

- Signed x86 and ARM64 builds compiled. The stock Gecko artifact was pinned and its SHA-256 verified. The matching ARM test binaries are in the ZIP only, not Git.
- **18/18** independent real-socket Java origin controls; **8/8** stub controls. **11/11** Chromium DOM controls plus **2/2** Chromium DOM trials with the shipped same-device Java origin and only the native Gecko port doubled. Desktop Gecko also reproduced the old form-policy 403 and confirmed login and Save use real successful form responses under the corrected policy. None of these desktop results establishes Android or physical privacy.
- **No integrated native A/B run.** The cloud stock API 28 x86 guest reported completed boot (223.49 seconds in the SDK-formatted attempt) and accepted companion APK streaming, but the software-emulated storage was not able to finish that install within the bounded lab attempt. No launcher tap, Gecko/Binder action, or handset case is claimed from this test. This is a lab I/O limit, not a handset or app verdict.

The phone receipts deliberately say **BRIDGE PATH OBSERVED**, not **P6 PASS**. The stub does not validate DeepSeek/model decisions, provider egress, or cost. Device-wide logs and crashes, Recents and system/persisted screens are not proven by these two redacted receipt screenshots. The original real-model and all-required-sinks physical P6 gate is still open. No production code, version, PR, merge, or release.

## P6 handset result · original phone-only kit

**FAIL, not a pass.** Kaiser read receipt `FILED-7B9756227E89` from the screen on 2026-12-11. Trial A attempt 4 reported **4 canary matches in 10 sampled channels**. The receipt did not name the matching channels or distinguish four occurrences from four distinct exposures. It showed Save arrivals/writes **1/1 observed, not final**, and positive control **1/1**. Fixture sign-in matched; login and mixed reads and Binder capture were refused; the connection dropped and rebound without replay. Attempts 1–3 were reported **FAIL, INCOMPLETE, FAIL**. Trial B attempt 1 subsequently reported **FAIL**, also **4 matches in 10 sampled channels**. B showed **0 arrivals / 0 writes observed, not final**, control **1/1**, fake sign-in and the same login/mixed/capture refusals and rebind without replay. This is consistent with cancellation on the device, but it does not establish terminal zero or all hand-back witnesses. The identical aggregate counts do not identify a channel. Host checks did not cover this handset failure.

The app's `FLAG_SECURE` blocked screenshots as shipped. No screenshot or further retry is requested. Do not rely on the existing kit for privacy; no real account or credential was used. Overall P6 remains failed pending diagnosis and a verified revision.

### Diagnosis of the old package

- The exact shipped ARM companion's DEX confirms that stock GeckoView `GeckoSession`'s Navigation and Progress handlers call Android `Log.d` with the complete event URI, **before any conditional branch**. The old private LOGIN and MIXED document URIs each contained the same per-run fixture access capability. That value is explicitly counted by the canary scanner, so these two documents and two call sites explain a concrete path into **companionLog**. The old source disabled the Gecko **web console**, which does not switch off these native Java log calls.
- This is a definite unsafe logging path in the shipped package and the best explanation for the repeated four-match reading. It is **not** retrospective proof that exactly those four occurrences were counted on Kaiser's phone: the shipped receipt stores only the aggregate and combines file hits with stream hits. A read chunk can group occurrences. The old receipt cannot identify a second sink or prove the absence of one.
- The ten figure is the number of nonempty sampled stream categories, not the number of leaking channels. No distinct clipboard, Recents or accessibility observation was in that tally. `FLAG_SECURE` protected screen capture, not navigation logs, Binder or other data paths. [Android log disclosure guidance](https://developer.android.com/privacy-and-security/risks/log-info-disclosure) · [Android secure window guidance](https://developer.android.com/security/fraud-prevention/activities).

### Quick repair candidate · verification and handoff decision

**Historical handoff decision: the earlier candidate ZIP was withheld.** The code below is available for review, not a claim that the original P6 bar was met. The older handset A and B failures remain the only phone evidence.

- Candidate source `bc2255cab2c432d88e5b528c6cd91ffe73645d59` is probe-only. No production Rivet changes, version changes, PR, merge or release. Private fixture document addresses no longer contain the access capability; an exact companion-only request header still authorizes the two private loopback views. The independent HttpOnly cookie check remains. The canary matcher now reports redacted counts by sink and class, brackets own-process log coverage, and treats missing required observations as incomplete. The fix does not suppress the GeckoView Java URI logs.
- The new runner has one Start tap per trial after both probe APKs are installed and Airplane mode/Wi-Fi are set once. It returns one result line and optional count-only clipboard copy. No screenshot or real account is required. The automatic fixture operator reuses the real revoke, queued-callback rejection and fresh hand-back path but does **not** prove a real human takeover action. The tiny deterministic stub does not prove a live model or provider boundary.
- The old not-final ledger is independent of the privacy verdict. With real sockets and a controlled delayed empty FIN, the old source reported an incomplete ledger despite the expected Save/control counts; the candidate waited for actual EOF and closed the gap. A desktop Firefox trial reproduced the same old/fixed difference with a real A Save. These do not establish which gap occurred on the handset. Unfinished, late or partial requests still prevent a terminal zero claim.
- Host evidence: **24/24** real-socket controls, **6/6** receipt checks, **13/13** browser DOM checks, **11** private-origin request checks and **5** detector controls. Exact pre-release sink registry failed **2/3** schema controls; final registry passes **3/3**, with direct JVM confirmation that clean and planted buffers are counted. Real desktop Firefox confirmed two authorized private views and separate HttpOnly fetches, with no guard on the separate safe host. Desktop Firefox using the exact synthetic login script and a simulated native port saw one login POST despite two commands, a correct A Save **1/1**, positive control **1/1**, and a clean terminal drain. Those were not Android A/B trials.
- Both signed ABI pairs were compiled and inspected. The verified ARM64 candidate ZIP is **97,803,854 B**, SHA-256 `6a19c3af0cf98e2fcd6c319b0ad55b3e2725b228f1c2919d75c63aab23bdb7a4`; it was **not delivered**. The corrected Android software emulator failed at the stock guest's first-stage `/vendor` mount (21 attempts in the copied guest, then 4 under the no-cache fallback); ADB remained offline. Neither candidate APK installed or ran there. This is a lab blocker, not an app verdict. There are **0/2 verified corrected native trials**.
- Android Loader/header delivery, protected-page witnesses, clean named live log samples, actual signed Binder, A's final 1/1 and B's sealed zero with a live positive control must be observed together before distributing. Device-wide crash dumps, isolated Gecko/system logs, clipboard access, Recents/recording and privileged accessibility are not proven by these host results or by an app-level scan. [Android logging](https://source.android.com/docs/core/tests/debug/understanding-logging) · [Recents capture control](https://developer.android.com/reference/android/app/Activity#setRecentsScreenshotEnabled(boolean)) · [Accessibility service scope](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo#FLAG_INCLUDE_NOT_IMPORTANT_VIEWS).

### P6 Quick · owner-authorized handset test with visible launcher

The owner unparked P6 on 2026-12-11 and authorized trying the host-checked build on the same phone. This supersedes only the previous hold on handing over a kit; the two original FAIL results remain. Candidate source `6847daadcdfd69d997e54cdadba7dfad749b9933`, tree `351222cc2a494ad97e8c164e62da9698267244c6`, based directly on `99901a23`.

- **P6 Quick Browser** is visible in Android's app list with its own icon and name. Tapping it opens only a static info screen. The signature-gated launch and Binder service and the unexported browser screen did not change. **P6 Quick Test** is the only app used to start trials.
- Extract the ZIP and install APK 1, then APK 2 (these are distinct from the original phone pair; no uninstall). Set Airplane mode on and Wi-Fi off once, before opening P6 Quick Test. Tap **Run A** once and read its result; tap **Run B** once and read its result. Optional **Copy A** or **Copy B** copies only the redacted result line. No screenshot, account, internet model, USB, PC or ADB is needed for either trial.
- ARM64, Android 9 or later. ZIP **97,807,747 bytes**, SHA-256 `69557a299b45fb23a107f874239bdfaac3fafb2679207dfafc4b99328275ec5e`. Browser **213,104,704 B**, SHA-256 `cacfce3d28d3e2c044be40900f433ad48f2dab6e105ba648de943456cd4735ec`. Runner **103,320 B**, SHA-256 `dc71788dcb0efecf9c542d7fafbfac306f2cbf5392d7fa46a569675fbf16956c`. Both valid v2, matching signer; final APK manifests, launcher resources, existing signer gates, stock pinned ARM Gecko library, ZIP CRC and inner checksums inspected.
- Host checks: 24/24 socket, 8/8 stub, 6/6 receipt, 3/3 sink wiring, 13/13 Chromium DOM with native port simulation, 11 private-origin requests, and 4/4 launcher checks; the original no-launcher manifest failed the launcher witness. No Android install or on-device launch for this revision. **0/2 verified device trials at handoff.** The subsequent owner-reported results are below. A run uses a deterministic stub and automatic fixture operator, not a live model or human takeover.

## P6 Quick · final handset evidence (2026-12-11)

**PASS at the Quick probe scope only.** Kaiser provided these redacted receipts from his physical handset for the delivered ARM64 Quick launcher kit (source `6847daadcdfd69d997e54cdadba7dfad749b9933`, ZIP SHA-256 `69557a299b45fb23a107f874239bdfaac3fafb2679207dfafc4b99328275ec5e`). These are owner-reported app receipts, not an independently collected handset trace.

```text
A#2 OBSERVED | saves 1/1 final | control 1/1 | automatic probe | matches/samples binderIn=0/82 binderOut=0/81 geckoPortIn=0/18 geckoPortOut=0/14 protectedPortIn=0/6 protectedPortOut=0/1 stubIn=0/4 stubOut=0/4 originIn=0/10 originOut=0/10 companionLog=0/97
B#1 OBSERVED | saves 0/0 final | control 1/1 | automatic probe, stale action rejected/new snapshot | matches/samples binderIn=0/93 binderOut=0/92 geckoPortIn=0/18 geckoPortOut=0/15 protectedPortIn=0/6 protectedPortOut=0/1 stubIn=0/4 stubOut=0/4 originIn=0/9 originOut=0/9 companionLog=0/90
```

A recorded one actual Save arrival and one write. B rejected the held action before dispatch, then verified a new ownership token and fresh snapshot; the final independent loopback ledger showed zero Save arrivals and zero writes. The separate write control was 1/1 in both trials. Both receipts reported zero fake-value matches in the 11 named, sampled channels (327 A samples and 341 B samples). No result was supplied for Quick A#1; none is inferred.

The scoped test exercised real signed Android Binder, GeckoView and the local origin against an offline fake site. Quick used a deterministic stub and automatic fixture operator. It does not establish live model or provider behavior, human takeover, or device-wide privacy. In particular, the bounded companion log sample does not cover other Gecko processes or system logs, and there is no evidence here for all native crash files, Recents or screen recording, clipboard, privileged accessibility, or device-wide network capture. Unsampled channels are unverified. The earlier phone-only A and B failures remain historical results and are not reclassified. The full P6 gate is not met. No merge, PR or release.

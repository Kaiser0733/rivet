# Batch E · combined source checkpoint

**HOLD. This is not an installable release or a phone pass.** The integrated candidate includes the A–D repairs. WebView remains the default; the companion is optional, human-operated, and still gated by engine and device checks. The v1 bridge exchanges status only. No personal page, signed-in action, real guest tool or model access is enabled. No APK was assembled, signed, uploaded or delivered. No push, merge, release, owner quota or live cache test.

## Exactly what was tested

Product `4e996f772af688df74891e1e38e0f8aa5705bef6`, tree `d4b66354e435ec527ea5e15491e066e6638de69e`. Linear history from E1 `e6f129393cf405dbff8a1207f7e38508f7c7cc6d`, above the A–D repair `b1f6e178`. Every changed Git blob and file mode matched the original frozen lane deltas; 66 distinct paths, no overlap. The engine API prerequisite appears once. This report and the engine lab guide are documentation-only additions after the checks.

| Lane | Frozen source | Source paths | Independent evidence tip |
|---|---|---:|---|
| Engine | `fe86ff15 → e986c3dc → c1bbdaf3` | 11 | `a0222983` |
| Owner QA | `005a1cbb → 6f2359b8` | 6 | `047a1de3` |
| Isolated guest policy | `0502c5db` | 4 | `6b47a105` |
| Host | `c81510f2 → e2aa62e3 → 31e3a43e → dc7855c3` | 24 | `d1848a5e` |
| Companion above `fe86ff15` | `20fca465 → 0698a702` | 21 | `ce08816f` |

### Combined-tree evidence only

- Python 3.12: **138/138** in `scripts`, **25/25** in `rivet-browser/qa`. No skips. Run `python3 -B -m unittest discover -s DIR -p 'test_*.py' -v` in each directory's parent with the corresponding directory name.
- Offline [engine controls](rivet-browser/qa/engine-lab.md): exact 15 source hashes before and after. Per side, 10 Java files compiled and four JS modules parsed. The three observed address-log calls dropped to zero, three callbacks remained, two diagnostic payload constants dropped to zero, and six synthetic JS log emissions dropped to zero. No claim about the rest of Gecko or Android logs. SDK 37.2 dependency inventory: **51/51** pins matched without a runtime.
- Offline, single Gradle worker, JDK 21. Two compile-only browser variants, **31 tasks**, checked the pinned Gecko 162 declarations. Both outputs included the actual activity, qualified factory, engine and delegates. No renderer was linked by that test. A cloud reset interrupted a prior compile; only the completed run after exact source recovery counts.
- Inert browser debug and release: **121/121 in each variant**, 19 suites per variant, zero failures, errors or skips. Each includes three repeat-path cases, four wire cases, 12 guest-port and eight snapshot cases. Both merged inert manifests and packaged resource checks passed. The inert class outputs contain no Gecko linkage. The same test in two build variants is not two independent physical trials.
- Host focused regression: **508/508** in 114 XML suites with no failures, errors or skips. Same host filters as the lane report below, plus `--tests '*.PromptPrefixTest' --tests '*.PrefixEfficiencyTest'` (three matching cases). Included Settings, status-only routing, worker, stalled turn, command receipt, plugin, shell, alarm and chess controls. This was not a full app run. Both merged manifests confirmed the private trial flag, API 26/35, source code 43, and a single signature-bridge use and companion query. No live cache, provider or device test.
- Source policy checks: host and companion agree on IDs, explicit launcher, signature permission, current certificate pin, narrow package queries, and one bridge service. The status channel still has four methods and no navigation or observation payload. No host Gecko import, visible guest binding, updater change or added application binary. These checks do not verify cross-UID behaviour or a packaged program.

### Before a phone verdict

1. Rebuild the expanded patched ARM64 library through approved private infrastructure and verify it. The earlier three-log feasibility run and the historical stock archive are **not** admissible engines. Verify the real manifest, resources, DEX and native contents. Obtain the exact approved icon and verify both launcher masks.
2. Use the existing production signer under owner control. The host source still says code 43; the reported install is code 45. An owner test candidate must advance beyond the **current** installed code and include the private alarm trial. Never uninstall or clear either app, transfer old profiles or expose a signing key. State measured sizes before a private transfer.
3. Run the [physical matrix](rivet-browser/qa/acceptance.md) against those exact bytes. Android install orders, Binder trust, system logs and other privacy sinks, independent controlled origin, real human Google sign-in, safe restore, takeover/hand-back, Stop, no replay, PSS strictly below 1,953,125 KiB, token behaviour and A–D handset regressions are unverified. Watch/take controls and guest logic in fixtures are not a live agent route. Missing controls or coverage mean **not qualified**.
4. Keep signed-in access disabled. The [conditional phone walk](rivet-browser/qa/owner-phone.md) is not a test invitation. No F–H delivery or public distribution follows from this checkpoint.

## Independent lane records

The following are the original lane reports, not extra runs on the combined tree. Do not add their totals to the counts above. Earlier historical reports follow once.

## E · Host browser selection and the manual companion boundary

**Base:** `e6f129393cf405dbff8a1207f7e38508f7c7cc6d`, carrying the A–D repair line. **Product:** `dc7855c3e5c6bb92107e1c4ce3775d1dd9ae0364`. No APK was assembled and no live provider was contacted in this lane.

- Settings → Browser is separate from Browser memory. Built-in is still the default. Selecting Rivet Browser requires an enabled, signed pair and a live reply; failure does not grant access. A missing, replaced or dead app after selection does not switch back. The user can switch back even when the companion is gone.
- The app checks the release pin on both sides, separate UIDs/current profile, the exact launcher, service and signature permission. A fresh explicit binding has a three-second status deadline and closes on completion, cancellation, death or timeout. A foreground user tap opens the launcher without a URL, cookie, page, task or action. A reply is a point-in-time status, not a continuing lease.
- Switching is blocked during active or waiting turns, browser operations or teardown. Old tool tickets cannot regain access after a round trip. Coordinator and worker do not get WebView tools on the companion path. Stale requests get a refusal instead of a page, and hidden WebView UI, browser previews, phone shots, URL handoff and direct phone-tool launch of the companion are fenced. Project workers and non-browser tools do not depend on WebView availability.
- This is **manual-only**. The compiled v1 interfaces carry integer codes, counters, nonces and a callback handle, not observations or commands. The agent cannot read, act on or replay a private tab through this channel. There is no live companion task to hand back or auto-resume yet. The existing in-app WebView is a separate profile.

### Evidence

- **Host JiT:** Exact E1 with only the candidate test fixtures: **1/6 passed**, then **6/6** on this product. On E1 a saved companion choice still exposed WebView tools, a stale status call returned WebView details, and manual entry opened WebView. Both 360 × 720 dp Android 13 walks reached Browser memory but found no Choose app selector. On the product the missing app is explained on repeated taps, its prior selection does not cause fallback, and the user can explicitly restore the built-in browser. The unchanged default control passed on both. An earlier walk failed before the sidebar, so those early failures were discarded; the matched run cleans up the prior browser and verifies the settings page first.
- **Focused app:** **505/505** in 112 non-empty XML suites, no errors or skips. The 18 new host tests include the six above, API 26/28 blocked routes, both worker and coordinator, fencing, cancellation, failed saves, old tickets, existing chat and settings. Additional checks: 379 browser, 24 worker/registry, 13 A transport and receipts, 3 B plugin, 22 C terminal and 46 D alarm/chess. This is not the full app suite.
- **Independent wire:** The candidate `BrowserWireTest` on E1 sources passed 3/4 (the release pin was null); **4/4** on this product's shared sources. The compiled host interfaces have two calls and two callbacks, and the app-owned debug classes JAR contains the release pin and no Gecko implementation classes. No install or cross-UID test is implied.
- **Manifest:** Both dedicated permission and package-query controls failed against E1 and passed here; runtime manifest module **38/38**. The generated debug and release main manifests passed the same narrow package/permission checks, app ID and alarm trial checks. Code 43 remained untouched.
- **Python:** Default CPython 3.12: 135 passed, three shared-extension skips. With the host's CPython 3.12 shared SSL and Unicode modules plus their matching SSL libraries, **138/138** including the loopback fixtures. That count includes the 38 manifest checks.

**Replay:** JDK 21, SDK 35, Gradle 8.13, offline Robolectric, one worker and one fork. Copy only `BrowserCompanionRunJiTTest.kt` and `BrowserSettingsJiTTest.kt` into the same test packages on exact E1 for the host negative control. Use the candidate manifest test module against the parent validator for the two corresponding checks. The fixture model captures requests locally; it is not a paid or signed-in provider.

```sh
./gradlew --offline --no-daemon --max-workers 1 -Pkotlin.compiler.execution.strategy=in-process \
  -PrivetAlarmTrial=true :app:processReleaseMainManifest :app:testDebugUnitTest \
  --tests 'com.kaiser.rivet.browser.*' --tests '*.Browser*Test' --tests '*.ThinkingIdleJiTTest' \
  --tests '*.PlanReceiptJiTTest' --tests '*.ProjectPackSettingsJiTTest' --tests '*.PluginSettingsTest' \
  --tests '*.TerminalTurnJiTTest' --tests '*.TerminalDispatchJiTTest' --tests '*.BuiltinTerminalJiTTest' \
  --tests '*.BuiltinShellJiTTest' --tests '*.ShellUserFlowJiTTest' --tests '*.Alarm*Test' --tests '*.ChessEntryJiTTest' \
  --tests '*.SubagentEngineTest' --tests '*.WorkerRouteJiTTest' --tests '*.SessionRunRegistryTest'
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

**Not verified here:** production install or upgrade on Build 45, two signed apps across Android UIDs, Gecko in the shipped companion, real profile retention, handset log capture, combined RAM, live takeover/hand-back or kill-mid-submit, real model behavior, token/cache savings and Samsung alarm timing. The host remains `com.kaiser.rivet`; source code 43 is unchanged. An authorized owner-only upgrade must use a version code above 45 and the same production signer. Do not uninstall or reset either profile. Public agent work and signed-in agent access remain off.

# Batch E1 · Personal companion and GeckoView adapter

Source: verified E1 `e6f129393cf405dbff8a1207f7e38508f7c7cc6d` → engine API prerequisite `fe86ff15d62d15f160c941ef1330179b2def5064` → `20fca4651007a0e46ba1b430c0bd0e90c8198c6f` → `0698a7022d7e9447d5d8c246fc6463320ec59675`. Product is private. No launcher in the inert build and no stock runtime fallback. The qualified manifest declares one launcher, a signature-protected status service and no URL or task dispatch through intents. The shared controller answers status without launching Gecko. Even a public-looking personal page cannot grant a lease. The old pure controller tests do not prove live takeover.

- A tap opens one ordinary Gecko session. HTTPS, redirects and committed origins are separate from typed search; errors, renderer loss, new windows and reposts never trigger a fallback navigation. Switch, close and off ask before dropping a settled personal page. A simple root can be offered for another tap in this process. Only selected slot/count persist, not page URLs, DOM, actions, passwords or submitted forms. The engine profile is not cleared on stop.
- The view detaches across rotation, not the live session. Slot-bound callbacks and detached native controls are discarded. The companion owns the monotonic idle check and pressure callback after the window leaves. Media and active copying withhold idle; closing the last tab does not hide a resident runtime from idle. Off is wired to release the session, request Gecko shutdown and end only the dedicated companion process.
- Downloads need an explicit local tap and a separate Android document choice. No automatic app launch, raw site filename, shared workspace or public model output. One transfer at a time, 128 MB cap. A cancelled/interrupted copy can leave a partial document; the user must inspect it. Trusted audio autoplay prompt only on a matching visible origin. Device permissions, uploads, popup windows and form resubmission are denied here.
- Parent JiT on clean `e6f12939` with only `BrowserRepeatJiTTest` (SHA-256 `58102df4cf0628e51653bb41fc2727da3a07775bcbf47ed1db1c9f0f9489fdd8`): 1/3. Two precise failures: line 28 expected one Go handoff but saw two; line 51 lost a newly typed draft on background/return. Explicit retry after failure passed.
- On `0698a702`, from `rivet-browser/`: offline, one worker, JDK 21, SDK 35. `:app:testDebugUnitTest :app:testReleaseUnitTest` gave **101/101 per inert variant** (17 XML suites each, no skips/errors/failures). Each had matched JiT 3/3, document 18/18, window 4/4 and download 3/3. The window uses a host fake and the download checks do not exercise a real provider. `python3 qa/verify-pair.py inert` passed both merged inert manifests and resource policies.
- Separate `:app:compileDebugKotlin :app:compileReleaseKotlin -Privet.gve.checkOnly=true -Privet.gve.api=<verified 162 API JAR>`: 31 tasks executed successfully. Activity, factory, Gecko engine and delegates were present as class files for both variants. The API-only source check deliberately does not load or package the stock engine; its manifests do not prove the admitted build. No shipping engine, Google login, device, RAM, Binder or dynamic privacy claim follows.
- Seven source-manifest assertions and eight negative application-source checks passed. These do not inspect an actual merged engine or system log.

**Holds:** No admitted engine in these checks, real production package/signature, matched cross-UID Binder, approved icon, synthetic isolated lab, physical renderer, actual Google session, download on device, process/PSS tracing or zero-private-URI logcat evidence. No live-model traffic, cache check, signed-in agent access, site state export, real watch/take/hand-back, stock substitute, APK assembly, merge or release. No claim of a complete E verdict.

### Batch E engine/privacy lane • HOLD • 2026-12-13

Private changes on E1 `e6f12939`: `fe86ff15` isolates compile-only API declarations;
`e986c3dc` adds a pinned replay, 14-file secondary source patch and separate
SDK 37.2 consumer; `c1bbdaf3` adds the count-only lab collector. No binary checked
in or published. [Operator procedure and scope](rivet-browser/qa/engine-lab.md).

- Pinned Firefox parent and patched candidate both compiled 10 Java files,
  parsed four JS modules and matched 15/15 source hashes at each stage.
  Address-bearing Log.d calls 3 → 0; callbacks 3/3 → 3/3; two selected payload
  constants 2 → 0; actual JS forwarding methods with mock sinks 6/6 → 0/6.
  These are component controls, not app-level Android privacy evidence.
- 17/17 host tests. Offline AGP 9.5.3 runtime inventory 51/51 matched;
  missing library and stock inputs both blocked. Both replay bodies passed
  Python syntax checks. No candidate AAR was built locally.
- [Public feasibility run](https://github.com/Kaiser0733/rivet/actions/runs/49074855338)
  used 6,067 MiB for checkout (89,893 → 83,826) and 5,162 MiB thereafter
  (83,826 → 78,664). Even counting 1,037 MiB disk and 4,933 MiB free RAM
  scratch together at recovery, only 4,434 MiB remain after the 1,536 MiB guard,
  short of the observed post-checkout footprint alone. The verified sparse
  audit tree (~93 MiB, 489,949 indexed paths) is not buildable. The validated
  checkout guard needs 10,240 MiB free on one volume. Another shared RAM mount
  would compete with Java and the OS, not add physical memory. Here only JDK 21,
  build tools 35/36 and an x86_64 emulator image were found, not the validated
  JDK 25 / Android build tools 37 library builder or an isolated ARM64 pair.
- Remaining HOLD: reproduce twice privately, review release compatibility and
  provenance, inspect signed pair, run the physical log matrix with both live
  stock controls, independently review other sinks, acceptance and handset
  behavior. No APK, install, credentials, Google, signing, merge or release.
  Authenticated agent access remains off.

# Batch E2 · guest semantic fence, offline only

**Manual-only runtime.** The read-only policy has no shipping issuer, guest profile, renderer, IPC method, consent path, or provider hook. It grants no access to personal pages, even if a page looks public. A storage verdict in a unit fixture is not isolation on Android. Signed-in access stays off.

- Product `0502c5db51501d66596f79fcc19c7b157bb0633c` (tree `9b9a74eb85f37023c4b450bd03fa0722490a53c0`), parent `e6f129393cf405dbff8a1207f7e38508f7c7cc6d`. The two implementation and two test files live under `companion/semantics/guest` to separate this narrow guest policy from personal browsing. No other product path, build, manifest, AIDL or model request changed.
- One native review binds one guest document to E0's current lease. The port samples trusted local state under the same owner fence at read, receipt, row lookup and last export. Current binding, task, route, page and top frame must match. Unknown or mixed views stop reads. Public status alone is insufficient. There is one outstanding read or reply and no effect verb.
- Field handles belong to an immutable, pre-reviewed catalogue. A renderer reply supplies field identity and state only, never on-page text or a URL. The format has no authority token. Full evidence carries a fresh local display handle; deltas carry base/new revisions and ordered changes or removals. A bad or missing base gets at most one fresh full view per selection. Over-cap surfaces are rejected whole, not silently clipped. This pilot does not paginate or extract arbitrary text.
- The exact cumulative D parent `b2cbc493` and repaired A–D `b1f6e178` had no companion or IPC source. E1 had only connect/status AIDL and no guest semantic port. These are missing-feature witnesses, **not** historical exposure or compile-error reds.

## Evidence and gaps

Kotlin K2 2.1.10 targeting JVM 17, JUnit 4.13.2: **20/20 passed** (12 `SemanticPortTest`, 8 `SemanticSnapshotTest`). The same compiled tests on a disposable copy with storage, surface, sender, final-view, recipient, row, resync and bound checks weakened had **14 assertion failures** and 6 passes. The faulty copy is not committed. Both runs use the unmodified E1 owner and wire. Tested input diff `git diff --binary --full-index e6f12939 0502c5d`, SHA-256 `b8aed363d5a24c2a45b4fdac31e4cac923f1d5668655ef04f8f92b2b55a64032`.

Checks covered an authorized synthetic guest, personal and unknown profile refusals, an unrecognized frame, tab limits, mixed/private or changing views, changed routes, Take while waiting, hand-back, late replies, missing and duplicated rows, and hostile/oversize labels. A same-revision no-op encoded as `delta 1 1` (9 UTF-8 bytes). The 24-row positive at the 96-byte label limit stayed below 3,072 bytes. Neither number includes transport overhead or measures a provider token bill.

To repeat the focused test on a full checkout, compile `BrowserWire.kt`, `BrowserLease.kt`, `BrowserControl.kt` and the four files in this product diff together, then run JUnitCore on both classes in `com.kaiser.rivet.browser.companion.semantics.guest`. This lane did not run the full Gradle suite, a real renderer or a physical device. No network, APK, signature, owner account or provider quota was used for these tests.

**Still gated:** actual Android guest isolation and destruction, trusted native sender and visibility evidence, host-side per-send and history checks, memory, no-log testing and physical takeover. Nothing here observes personal tabs or authorizes a browser action. No user data, renderer attachment, signed-in task, production egress, live billing or cache claim.

# Batch E · independent owner acceptance preparation

**HOLD for physical validation.** New QA only. No product fixes, build or owner handoff. No app code, updater, version, provider or credential changes.

- Exact E1 base `e6f129393cf405dbff8a1207f7e38508f7c7cc6d`. Checkers `005a1cbbc8ad4a970fc40b24e896648eefcfa667`; protocol `6f2359b8034755b672c0fdf319efc503cff5a89b`. Six added files under [rivet-browser/qa](rivet-browser/qa/owner-checks.md). These are new validators and test instructions, not parent-red product fixes.
- `python3 -B -m unittest -v test_owner_acceptance` from that directory passed **8/8**. The live A/B and memory command lines also accepted valid synthetic fixtures and refused invalid ones. Not additional device trials. The 1,953,125 KiB boundary is exclusive.
- Android build tools 36.0.0 verified the original owner Build 45 package, signer, version and local alarm trial. The old P6 Quick Launcher matched the 15 native files but failed the companion identity check. Matching native bytes alone do not establish an upgrade, patched logging or privacy.
- [Lab protocol](rivet-browser/qa/acceptance.md) separates system logs, other privacy sinks, takeover/no replay, complete process memory and A–D retests from the [conditional phone walk](rivet-browser/qa/owner-phone.md). The private main update must exceed the verified installed code and retain the exact production signer. Never uninstall or clear data. Quote the actual transfer and installation sizes before any download.
- No signed pair, physical install, live model, Google sign-in, privacy, human takeover, memory, token or cache verdict here. Signed-in agent access remains off. No owner quota, public binary, merge or release.

# Batch E1 · manual browser controls on an inert port

**Not a browser release.** Both offline unit-test variants passed. No engine or launcher is installed by this change. The unregistered activity uses an unavailable engine port and shows that browsing is off. The earlier engine and phone holds still apply.

- Parent: E0 report `30046423a5c6d229dd48e4ec536b8ee739f7641a`. Product: `4655935f4dc4c9309613e904c0abe7904a9c11f6`, tree `5961c8b0dad60e88961e7efb83970d927a143653`.
- Only 19 files in the independent companion's native controls, string resources and tests changed. Git comparison found no change to the Android manifest, primary app, shared IPC, dependencies, build scripts or updater. The default remains WebView. No provider or model calls, APK, push, merge or release.
- **Address bar.** Go/IME commits one HTTPS destination or an encoded search. Invalid schemes, malformed hosts, ports and userinfo do not become searches. Host display uses a canonical origin supplied to the inert fixture. No typing requests, external open, cleartext retry or failed-domain fallback. The parser is not a DNS, redirect or network policy.
- **Tab and lifecycle policy.** Two tab slots, one active visit. Releasing the previous visit must succeed before a switch; old visit/load callbacks cannot act on a replacement. Only a four-byte layout (version, count, selection, check byte) can round-trip. No addresses, history, cookies, forms or credentials are restored. Restored slots report unavailable content. Phone profile recovery, popup and Gecko session handling are not implemented here.
- **Native controls.** Ready, Watch, Take, local barrier, hand-back, Stop and unknown-result states use E0's owner gate. In the fixture a delayed snapshot cannot override Stop or a private transition. Back cannot drive a watched page. Hand-back uses a fresh public-view callback and keeps the same visit. A changed tab or scope requires ending the old grant before fresh consent.
- **Idle.** A fake monotonic clock exercised 5 minutes and one-time 10/20-minute intervals, active user/lease/load/media/download exclusions, pressure and closure. A stale lease could not extend the interval. No app, renderer or child-process death is inferred from this.

## Evidence

| Check | Result |
|---|---|
| Matched `BrowserHandBackJiTTest` | Exact E0 control sources: 1/3 passed. Both other-tab and other-scope cases wrongly returned a hand-back ticket. Candidate: 3/3 passed, including the same-tab/same-scope new-document control. Kotlin K2 2.1.10, JUnit 4.13.2, test SHA-256 `c71ddb1410faa212cbec4e43da9e9f017c57360ae8125604af8ded2b2a1598f8`. |
| New capability witnesses | E0 had no manual screen, address bar or tab controller. Not counted as an assertion failure. A temporary fault copy weakened the port range, two-tab cap, watch gating, stale-load check, layout check byte and lease exclusion. 19 of the 36 new cases then failed. Candidate: 36/36 passed. The fault copy is not committed. |
| Integrated Gradle | Debug 73/73, release unit-test variant 73/73, both without skips, errors or failures. The 36 cases above and the existing 37 are included, not additional runs. Native Android button, IME and activity fixtures used Robolectric API 28 and 35. The secure window flag and disabled empty state were checked, not physical screenshot or IME behavior. |
| Inert policy | Both variants' merged manifests and packaged resources passed. The signature-protected service remains disabled. |

Reproduce from `rivet-browser/` with the cached SDK 35, Gradle 8.13, AGP 8.9.2 and offline Robolectric 4.14.1 artifacts:

```sh
./gradlew --offline --no-daemon --max-workers 2 -Pkotlin.compiler.execution.strategy=in-process \
  :app:testDebugUnitTest :app:testReleaseUnitTest
python3 qa/verify-pair.py inert
```

The matched parent overlay used the unchanged test with the parent's `BrowserWire.kt`, `BrowserLease.kt` and `BrowserControl.kt`, then replaced those sources with the product versions. The portable product diff is `git diff --binary --full-index 30046423 4655935`; SHA-256 `702681038ef7a3fbd0b15e50f3bc37223f48a6f55d6b47436e3827243d87fef7`.

**Before activation:** wire one shared process owner and the real local barriers into the service, activity and eligible renderer. No running pair exists in this slice. Validate actual touch, keyboard, accessibility, origin changes, POST handling, TLS, permissions, files, downloads, restore, memory, launcher art and log safety on a qualified engine and handset. The local layout codec and idle policy have host evidence only. No live sites, account login, page observations, agent browsing, physical takeover, signed-in qualification, cache or token measurements were run.

# Batch E0 · inert browser control and engine preflight

**Host checks passed. Browser and device gates remain on hold.** This is not an installable browser. Rivet still uses the built-in WebView. The companion is a separate, disabled build with no engine, launcher or network permission. Signed-in agent access stays off. The A–D handset verdict below has not changed.

| Input | Git object |
|---|---|
| Repaired A–D parent | `b1f6e178a5717db2801565d7342157f604c7ef83` |
| Control and recovery lane | `10708ac1ee89d9d20e7d1909d7070a49982051cc` |
| Scaffold and engine review lane | `4f8cd0159692443edf8c4236842f56940d88cc97` |
| Combined product | `8240851cbe659ac3bfb854f4223e7ae7cc7fae9f` |
| Combined product tree | `057c4fb75f61a7a7f61e8d50a43fdd028b7d4b33` |

All 35 files (15 control, 20 scaffold) matched the integrated test input byte for byte and the two product snapshots. This commit differs from the parent only in `browser-ipc/` and `rivet-browser/`. A Git comparison of every other path returned no changes. The primary `app/` tree is still `e205307296ec5ee0fb8dd37898c26b7dad8e8dc9`. No primary Gradle settings, provider payloads, prompt, tool order, permissions, browser selection, signing, version or updater changes. The parent's 2,780 app tests were not rerun here; there was no new live token or quota measurement.

## E0 control, ownership and recovery

- **E01.** The canonical AIDL in `browser-ipc/` has fixed method IDs and fixed primitive fields plus a callback reference. One-way connection challenge and ordered status use one fresh binding, a 1 KiB ceiling, a four-entry worker queue and checked callback identity. Package records must name the intended app, a separate, unshared UID in the same profile, one pinned current signer and the right build channel. No deployment pin is installed. The service is disabled in both merged variants. Opening a service in a test grants no task lease. No action, page content, password, script or file transfer exists over this wire.
- **E02.** A local dispatcher admits one native approval at a time. A bounded, single-writer journal stores only opaque attempt IDs and dispositions. A forced record precedes the last local handoff; normal acknowledgments do not confirm success. A corrupt or full journal blocks new effects. Verification requires separate receipt evidence. A prepared action can be cancelled before handoff, not by a timeout or a process restart after the uncertainty boundary.
- **E03.** The local owner gate separates human input, revoking, hand-back and watch states. Take/Stop invalidate old work and data exports before a local barrier unlocks input. Same-task hand-back requires a current, settled public page and fresh full-snapshot callback. New handles do not revive old ones. Private, ambiguous, sign-in and signed-in states stay closed. These are inert owner/row/receipt tests, not UI, rendered content, native input or live run integration.

| Check | Observed |
|---|---|
| Accepted parent | No companion or AIDL project, no bridge permission or pair to negotiate. New capability, not a D regression. Absence and compiler errors are not behavioral reds. |
| Same host tests with selected fences removed in a discarded copy | 14/20 failed, 6 controls passed: peer identity, protocol/sequence, final owner check, current row, page eligibility and unresolved-result admission. A second copy removing only row and page checks failed 2/20, 18 controls passed. The two sets overlap. Intact commit: 20/20. |
| Integrated debug and release **unit-test** variants | **37/37 each**, zero errors/skips. Per variant: 20 direct cases, 14 Robolectric cases (seven on API 28 and 35), three scaffold diagnostics. The same tests repeated across variants are not distinct device checks. Both merged resource/manifest checks passed. |
| Writer exited in an independent JVM without journal cleanup | Before mark, after mark, after inert handoff and after proof: cancelled / unknown / unknown / verified. The inert counter recorded 0 / 0 / 1 / 1 arrivals. No re-offer after reopen. This was not Android process kill, physical storage loss, a Gecko submit or an independent web origin. |
| Delayed action and data reply | Take unlocked human input before the blocked callback resumed. Old save reached the inert sink zero times, late export refused. After explicit fresh grant, a different action reached the sink once. |

Reproduce from the integrated `rivet-browser/` root with cached SDK 35, Gradle 8.13, Kotlin 2.1.10 and offline Robolectric 4.14.1 artifacts. The test runner used the shared lock and these Gradle tasks:

```sh
./gradlew --offline --no-daemon --max-workers 2 -Pkotlin.compiler.execution.strategy=in-process \
  :app:testDebugUnitTest :app:testReleaseUnitTest
python3 qa/verify-pair.py inert
```

See `app/src/test/java/com/kaiser/rivet/browser/companion/` in that build. Direct host checks used SDK 35 AIDL, javac targeting 17, Kotlin K2 2.1.10 and JUnit 4.13.2 against BrowserWireTest, BrowserTakeoverJiTTest, BrowserDispatchJournalTest and BrowserProcessDeathTest. Fault variants were local copies of this inert fixture only and are not shipped.

## Companion scaffold and engine hold

- **Standalone checks.** [Build and QA](rivet-browser/qa/README.md) uses a separate AGP 8.9.2 project. Three diagnostics checks passed in each variant and are included in the integrated counts above. In a discarded copy, removing the 255 count cap and adding a string input failed 2/3 checks (1,024 instead of 255, three entry points instead of two). Adding JUnit at runtime separately failed the dependency pin. No test dependency ships.
- **Merged policy.** The inert checker rejected 12/12 single faults: weaker permission, wrong export, Internet, wrong peer, backup enabled, an added activity, enabled bridge, cleartext, user CA, a lost legacy root exclusion, incomplete transfer exclusion and wrong cross-platform mode. These are structural checks, not device, Binder or backup proof.
- **Historical GeckoView.** [Provenance](rivet-browser/NOTICE-GeckoView.md) and [source/JAR/DEX witness](rivet-browser/third_party/geckoview/README.md). Both historical ARM64 DEXs pass URI data to Android logging before app callbacks. The exact P6 input returned HOLD (exit 1). Substituting Quick for the original returned unverified (exit 2). A review-only source diff applied to a disposable upstream file with three deletions and the expected postimage. No modified engine was compiled. The old phone observations do not certify OS, native or crash sinks.
- **Before real loads.** Qualify a supported upstream fix or an independently repeatable source build, assign an update owner and response window, verify dependencies and notices, then check every sink on the exact pair. The current 20 GiB volume cannot meet Mozilla's 30 GB free prerequisite. Reconfirm the package, signer, platform and ABI, and the chosen window-frame icon source, rights and hash. No alternate art or automatic login path.

**Not established:** installed cross-UID Binder, production signer or install order, physical preemption, service/renderer death, real storage durability, account or profile isolation, live provider or history gating, G1–G3 handset acceptance, engine privacy, RAM or token cost. No claim that approval, a fake receipt, a local callback or a host pass proves a real site write. No launcher, engine, paid call, APK, push, merge or release.

## Reproduce the portable product delta

```sh
git diff --binary --full-index --find-copies-harder -C100% \
  b1f6e178a5717db2801565d7342157f604c7ef83 8240851cbe659ac3bfb854f4223e7ae7cc7fae9f > e0-product.patch
sha256sum e0-product.patch
```

Expected SHA-256: `944b956c9750c7099788b5954047eb3afdd998704d582d9c7d8a5f964cedaee7`. The patch copies the unchanged wrapper from the parent. In a clean checkout of that parent, `git apply --index e0-product.patch` followed by `git write-tree` must reproduce the combined product tree above. This report is a later documentation-only change.

# Build 45 handset follow-up · A–D together · 13 December 2026

**Integrated host gate passed on rerun.** The device result remains FAIL until a new device run. These repairs ride with E; no separate repair APK, release, merge or live cache test.

Code and tests: `78d4062e488665694fbff937f9c729dc8d2e2538`, directly on D product `b2cbc493a524745f865a617b823f1134281d4ed6`. All 45 changed files matched the tested working tree byte for byte. The parent for failures was the actual owner build's source `7a10d1355acf90ea4e9f3925f9b790bdb7531edd` (run 48967619897), with only test overlays. Its debug manifest showed versionCode 45 and ALARM_TRIAL=true. Neither the version bump nor the distribution workflow or envelope was copied into the product. Both combined candidate manifests, debug and release, showed ALARM_TRIAL=true in the trial configuration.

## What the checks establish

| Host run | Result |
|---|---|
| Initial pooled parent | 60 run: 24 passed, 36 failed. Three fixture misses excluded (one virtual clock, two drawer lookups). The other 33 were behavioral assertion failures. |
| Corrected matched parent tests | A 16 failures / 26; B 7 / 67; C 8 / 13; D 8 / 11. These count assertions, not separate defects. The sections below identify the fixtures, follow-ups and controls. |
| Focused integrated Gradle | 649/649 passed, no errors or skips. These are included in the broader suite. |
| First full Gradle | App 2,778/2,780. Two outdated test contracts failed. Terminal emulator 2/2. No errors or skips. |
| Full Gradle on the final tree | App **2,780/2,780** in 467 XML suites; terminal emulator **2/2** in one suite. No failures, errors or skips. |
| Python discovery | Initially 132 passed, three extension skips and one outdated header-count failure. With the three named controls checked and host extensions available: 136/136, no skips. |
| Native host checks | Both command-owner-death and command-shell-state passed. The shell and detached descendant exited with the fixture owner. Twelve legacy and twelve state runs preserved NUL framing and exit status with no descriptor growth. |

**Why the full suite ran again.** `FeedbackDoorTest` matched a four-argument call. Chess adds a fifth callback. The revised guard still requires the existing feedback entry and dispatch, separately from Chess. `ShellUserFlowJiTTest` expected the next call to inherit a folder without permission to persist. It now first checks a fresh command and its approval location, then opts in with `rivet-session` before testing retention, owner switching and model changes. Both revised guards failed behaviorally against code 45 and passed on the combined tree when recompiled for each side. A preflight with mismatched compiled signatures was excluded. Only these two test files changed between the full Gradle runs.

**Reproduction.** JDK 21, Gradle 8.13, Android SDK 35, offline Robolectric, one test fork (640 MiB), Kotlin in process. The runner redirected build outputs out of the checkout. CPython 3.12.16 used matching host `_ssl` and `unicodedata` extensions for discovery; no Python package or shell was added to Rivet.

```sh
./gradlew --offline --no-daemon --max-workers 6 -PrivetAlarmTrial=true \
  -Pkotlin.compiler.execution.strategy=in-process \
  '-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=6' \
  :app:testDebugUnitTest --rerun :terminal-emulator:testDebugUnitTest --rerun --continue
python3 -B -m unittest discover -s scripts -p 'test_*.py' -v
python3 -B terminal-emulator/src/test/native/command-owner-death.py
python3 -B terminal-emulator/src/test/native/command-shell-state.py
```

**Handset handoff.** On the E build, exercise each change from its real entry point, interrupt it where relevant, switch chat and model, try again, then close and reopen. Keep a command that did not run distinct from one whose outcome is unknown. The no-resend check concerns ambiguous transport loss and timeout, not a completed but blank provider reply, an explicit rejection or a deliberate Retry. Do not infer an alarm wake just from opening the app or a provider failure just from a slow turn. Device and OEM behavior, live replies and billing remain unverified. Cache was not part of this handset report and is last, at the owner's discretion.

The per-lane commit references below identify isolated development work. The integrated code above is the single product base for E.

## A–D handset follow-up · A: silent turns, command receipts and moved chats

Product base `b2cbc493a524745f865a617b823f1134281d4ed6`. Tests first on the exact code-45 source `7a10d1355acf90ea4e9f3925f9b790bdb7531edd`, with `-PrivetAlarmTrial=true`. Its merged debug manifest showed versionCode 45 and ALARM_TRIAL true. Only tests were overlaid. The D-based candidate does not copy the trial workflow, envelope or version bump.

- **Silent turns** (`f0bf69a3189fbb725e62d5b8c511e1588bfc1efe`). The progress check required another complete line. It could not expire a socket waiting for headers, a missing next byte or half a line. A cancellable timer now applies the existing two-minute idle budget from dispatch and resets with actual progress. The OpenAI-compatible decoder counts reply, reasoning and tool fragments, not empty metadata. The timer ends with that stream, not the surrounding tool, approval or turn. Stop stays cancellation. One-shot request bodies block hidden HTTP replays. A timeout or dropped response no longer silently resends the prompt. A deliberate Retry reuses its one saved user row. Explicit provider rejection and pre-send connection failures retain their separate policy. The old transient-retry control now uses DNS instead of treating an ambiguous progress timeout as safe.
- **Command result** (`fce3311db29fb6c6e26375dc236132a37e270913`). In the fixture a five-minute review expired and dispatched nothing. The inner activity still said “Ran commands”; the outer fold could show completion above a retry question. Both now use the stored receipt. Expiry says the command did not run. A missing or uncertain receipt says the outcome is unknown. Denial, cancellation and failure stay distinct. Successful execution still reads as run. No model prompt or native permission was added.
- **Moved chats** (`d7e56e13976483c22392aa584be43108cbb01fee`). With no new-project turn, `/compact` used to report a scope error. A tiny new segment could leave no lasting reply. Both now leave a local, transcript-only “Nothing to compact in this project” receipt; a real reduction still shows the actual token estimate. No old-folder history goes to either model. A separately authorized global grant was advertised by name and could shadow a relative path in the new project. Moved chats now resolve relative names in the project and require the explicit `grants/<id>` route for a saved external folder. Listing `grants` and live permission checks remain available. This reproduced a real path ambiguity, **not** an unauthorized read on the phone.

**JiTTest.** Against the exact parent, 16 distinct behavioral failures and 10 passing controls across `ThinkingIdleJiTTest`, `ReopenedCommandJiTTest`, `MovedChatCompactionJiTTest` and `TranscriptActivityUpdateTest`. Reapply only those four test files for red, omitting `gatewayMetadataAndBlankDeltasCannotKeepThinkingAlive` and `replyReasoningAndToolFragmentsAllCountAsProgress`. Those two checks use a new decoder API. Run `./gradlew --offline --no-daemon -PrivetAlarmTrial=true -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest --tests '*ThinkingIdleJiTTest' --tests '*ReopenedCommandJiTTest' --tests '*MovedChatCompactionJiTTest' --tests '*TranscriptActivityUpdateTest'` with JDK 21, Gradle 8.13, Android SDK 35 and offline Robolectric. Two loopback cases use a 250 ms idle limit against delayed headers and a split line. The VM red was two sends for “Say OK.” instead of one. The initial VM fixture froze its own virtual backoff; it is excluded. Direct Kotlin 2.1.10/JUnit against the same Gradle parent classes with real backoff reproduced the duplicate and the folded Compose failure. The first expiry fixture also needed a consistent virtual clock before counting it.

| Matched host checks | Parent behavioral failures | Parent passes | Candidate passes |
|---|---:|---:|---:|
| `ThinkingIdleJiTTest` | 5 | 1 | 6 |
| `MovedChatCompactionJiTTest` | 5 | 7 | 12 |
| `ReopenedCommandJiTTest` | 5 | 1 | 6 |
| `TranscriptActivityUpdateTest` | 1 | 1 | 2 |

**Candidate.** Direct A preflight 42/42. The integrated Gradle run passed all 28 checks in the four classes, including two additional decoder controls. These overlap the combined results; do not add their totals. The same ordinary moved-chat sample on both sides estimated 7,796 then 7,961 tokens with 1,301 then 1,407 serialized message bytes and the same prefix. No new helper call or prompt text on this route. This is not a live cache or quota measurement.

**Still open for E.** Repeat both short turns, Stop, switch, reopen and deliberate Retry on the handset. Check approval expiry and a real command exit, move the chat, compact before and after a substantial new-project exchange, then reopen. No device trace established the reason for the two original stalls or whether the original five-minute command ran. No live provider, handset, APK, push, merge or release in this lane.

## A–D handset follow-up · B: local project overview

Product/testing commit `37edba674ead3a06cbc0909d6da1bccb71d9b087` on D `b2cbc493`. No phone wrapper, version, signing, prompt, model or pack-format changes.

**What reproduced.** The Build 45 button said **Install disabled**, meaning install with access off. Its handler was enabled. A touch on the real review control in Robolectric (Android 13, 360 × 720 dp) stored an off record; Cancel correctly stored nothing. A permanently dead tap did **not** reproduce on the host. Installation dropped back to the list with no direct Enable step. A slow local read hid Disable. Separately, revoking a pack could leave the pending selection looking armed; that did not grant the stale choice runtime access.

**Change.** Review now separates the access explanation from **Install pack** or **Replace pack**. Installation opens the off entry with the selected project and explicit **Enable for this project**. Fictional names stay in review. **Try on this project** uses the existing bounded registry and no model call. Disable stays available; leaving the activation discards a late result. A successful disable drops that project's matching pick, and removal or replacement drops picks for that pack. Cancel leaves the prior grant and selection alone.

**JiTTest.** Exact parent `7a10d1355acf90ea4e9f3925f9b790bdb7531edd`, Gradle debug unit runtime, merged versionCode 45 and `-PrivetAlarmTrial=true`. Direct JUnit/Robolectric ran the original four UI classes **7/7**. K2 2.1.10 then compiled the same final test sources against the parent and changed classes. Matched result: **60/67 → 67/67** across 15 classes, including **4/11 → 11/11** in the four UI classes. The candidate UI subset also passed 11/11 in a different order. Seven assertion sites, not seven independent product bugs:

- `PluginSettingsTest:72` and `PluginImportTest:85`: review action wording and access explanation.
- `ProjectPackSettingsJiTTest:150,198`: direct Enable after a simulated touch stored the disabled record; accessible Disable while a document query is held.
- `ChatPackPickerTest:206,218,232`: stale selection after same-byte replacement, removal and disable/re-enable.

Other controls cover two fresh metadata-only reads, no source-file opens or model sends during that flow, slash removal, Stop, grant loss, stale generation refusal, coordinator revocation, manual skills and the offline credential mock. Both loopback wire classes matched all nine requests: three sequences of 21,787 / 22,168 / 1,183 clock-normalized bytes with 54 / 54 / 1 tools and identical hashes. No live quota/cache measurement.

**Test accounting.** An earlier pooled Gradle parent subset had seven passes, three intended assertions and two API 33 drawer-navigation misses out of 12. The final probe uses semantic drawer navigation, still sends a touch to Install, and adds replacement/removal. The two navigation misses are excluded, not product failures. Initial preflight also needed recompilation against the changed composable signature and a Compose-aware wait for the held read. SQLite close warnings appeared on both sides. The host runs are not the device verdict.

**Next handset check, in E only:** In a project chat open Settings → Plugins → Review sample → Cancel. Reopen Review sample, scroll to **Install pack**, verify **Installed** and **Disabled**, check the project name, then **Enable for this project → Try on this project**. Only the real JSON should show recognized project entries and the build marker. Repeat after a file change. Pick the overview with `/ove`, remove the selection, select again, disable, reopen and check it is not armed. No standalone APK, merge or release.

## A–D handset follow-up · C: shell and Running tools (C4 and C6)

Source and tests: `22574ccdce2ef5da00402da33409b821ab34a659`, based on D `b2cbc493a524745f865a617b823f1134281d4ed6`. This section supersedes the older C working-state example below.

- **Agent shell.** Independent `run_command` calls start at the selected project root, or the explicit `cwd`, with a fresh environment. To keep a folder and allowed exports, first run `rivet-session` by itself. Only the same chat, project, grant, model route and autonomy mode can reuse that in-memory state. The interactive terminal is still separate. Opening a session does not copy a terminal's environment or history.
- **Controls.** `history` lists up to 24 redacted command summaries; `history -c` clears them. `rivet-reset` clears the folder, exports and history and turns persistence off. These are built into the foreground shell, not installed child-process binaries. They also work in shell lists and are visible to `command -v`. With no chat owner, history and reset report that the command is one-off.
- **Tools.** On narrow screens an active Running list comes first. Its collapsed rows show the project and a Stop button tied to the displayed process ID. The terminal card explains opt-in and reset. No new tool, provider call or schema change.

**Evidence.** The exact code-45 parent `7a10d1355acf90ea4e9f3925f9b790bdb7531edd` plus tests only, Gradle `-PrivetAlarmTrial=true :app:testDebugUnitTest --tests '*BuiltinShellJiTTest' --tests '*RunningToolsJiTTest'` in the pooled red run: **8 new failures, 5 existing passes, 0 errors or skips**. The failures were inherited cwd, inherited export, chained history, chained reset, unbound controls, opt-in and reopen, visible Stop, and the terminal hint. To replay red, copy only the six new methods before `omittedFolderAndExportsSurviveButApprovalPinsTheExactTarget` and the new Running test class. The five existing persistence tests explicitly opt in on the candidate.

Direct K2/JUnit/Robolectric preflight over the compiled parent: **13/13** passed on the C candidate. A separate temporary fixture changed only the host shell from `/bin/sh` to Debian mksh R59 (59c-41+b2). It reproduced the reported `fc: history functions not available` error; six parent failures became **11/11** passing shell tests. This repeats coverage, not 11 extra tests. No shell package was added to Rivet.

Additional direct checks: **163/163** terminal, process, Termux, fetch, existing Chess entry and wire controls. A first mixed run also included D's two new entry tests, still red without the D repair (163/165). Robolectric logged SQLite CloseGuard warnings at `CodingSessions.kt:1119`. Loopback requests stayed at 20,538 and 20,618 bytes, first change at byte 780. These are host checks, not a live cache or quota measurement.

**Still to verify on the combined E build:** actual Android shell and process cleanup; Stop, switch and reopen on the handset; interrupted-command reporting (A); Termux read, edit and 140-file sync. No independent APK, merge or release.

## A–D handset follow-up · D: alarm and Chess

**Host evidence only. The next device verdict belongs to E.** No separate APK, merge, tag or release. The failing owner build was code 45 with the private alarm probe enabled, not a regular build. Reference: `7a10d1355acf90ea4e9f3925f9b790bdb7531edd`, product `b2cbc493a524745f865a617b823f1134281d4ed6`. The repair changes source and tests only, not the code-45 packaging wrapper.

| Report | Reproduced on the exact parent | Candidate behavior |
|---|---|---|
| D1 · local wake | One indistinct receipt, no probe deadline, no offscreen alert or disabled-alert status. | A persisted **offline** job asks Android for a deadline 15 seconds after the target. Android can still delay it. A saved offscreen reply before reopening earns an offscreen PASS, never a killed-process or exact-time PASS. A foreground, post-return or late-exit result says why it cannot prove background delivery. The private check alone posts a generic receipt after completion if allowed. No model call, download, real alarm slot or tap to wake. |
| D2 · no alarm tool | With the chat moved Q1 → Q2 → Q1, opt-in succeeded but the provider request omitted `set_alarm`. A fresh project exposed only one overloaded function. | A move still revokes old consent. A fresh opt-in uses only the currently granted project's fenced context. The model sees `set_alarm(time, message)`, `list_alarms()` and `cancel_alarm(id)` only on eligible ordinary turns. Ask still requires review. The OS wake rechecks the route, credentials, project, grants, autonomy, prompt, pending messages and goal. A durable claim precedes inference. No recursive alarm or automatic post-claim retry. |
| D3 · no visible Chess | The existing **sidebar → Tools → Chess** path passed on a 360 dp host activity. There was no direct Tools button in chat and no local `/chess`. | Chat now has a Tools button while a task runs. Chess stays in the Tools header, above any process list. `/chess` opens the same picker directly and Back returns to the originating screen. Neither route queues a prompt. Select an eligible saved API and model, or enter a model ID under that account. Only an explicit move request can contact it. |

### Evidence

With only the three changed test files overlaid on the phone parent, **8/11 failed behaviorally and 3/11 controls passed**: `AlarmTrialTest` 4 red / 2 controls, `AlarmPlanProjectTest.river*` 2 red, `ChessEntryJiTTest` 2 red / 1 control. The merged parent manifest says versionCode=45 and ALARM_TRIAL=true. The River tests run the OpenAI-compatible stream client for `deepseek-ai/DeepSeek-V4.1-Flash` against a loopback interceptor, not a live account. They check the HTTP payload, not a model's claim about its tools.

**Candidate D slice: 83/83 Android host tests**, 0 skips, errors or failures, including **11/11** matched tests (do not add them twice). Commit `49bb6ce7e6bfaed6f89f7e67b6ed013bd102e71a` supplied the D code and JVM tests for the pooled run. No other lane's tests are included in that count.

- 43 alarm tests. The moved-chat mock wire excluded foreign text before and during a cold wake, retained it on disk, and made four expected posts (ordinary turn, setter, response, one wake). A repeated callback made no second wake. The unmoved route checked list, approved cancellation, opt-out and equality of the ordinary tool menu before and after. The local test exercises the actual alarm store, scheduler and callback; test time moves the stored target, not the OS clock. Existing tests cover Stop, expiry, grant loss, failed requests and non-replay.
- 26 chess/entry tests. Both direct routes reached the opponent picker during a live fixture turn without creating a second model request. Established board, API, lifecycle and concurrency tests ran alongside them.
- 14 slash/navigation/header tests. Separately, the Python navigation guard in `4c1378e20a0196d20427ecc2d6f27eba2ab7c732` requires the three exact header controls, separate alarm, pinned Chess button and slash route. Overlay that test alone on the phone parent: **13/16 → 16/16** on the D candidate with `python3 -B -m unittest scripts.test_redesign_navigation`.

The candidate uses the pooled A–D source tree on `b2cbc49`. The same D tests are present on the overlay and candidate. Both candidate debug and release merged manifests pass `python3 scripts/batch_d_jit/verify_alarm_variant.py --trial`; a merged manifest is not an installed APK.

Reproduce the D slices on JDK 21, Gradle 8.13, SDK 35 and cached Robolectric dependencies. The runner used the D filters below alongside the other lanes, a single test fork and the local offline dependency directory. To reproduce the red run, overlay only `alarm/AlarmTrialTest.kt`, `alarm/AlarmPlanProjectTest.kt` and `ui/ChessEntryJiTTest.kt` from this change under `app/src/test/java/com/kaiser/rivet/` on the phone parent. The ordinary slash-menu order test is updated on the candidate only.

```sh
# Phone parent with the test-only overlay
./gradlew --offline --no-daemon --max-workers 6 -PrivetAlarmTrial=true \
  -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest \
  --tests '*AlarmTrialTest*' --tests '*AlarmPlanProjectTest.river*' --tests '*ChessEntryJiTTest*'

# Combined candidate
./gradlew --offline --no-daemon --max-workers 6 -PrivetAlarmTrial=true \
  -Pkotlin.compiler.execution.strategy=in-process \
  '-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=6' \
  :app:processReleaseMainManifest :app:testDebugUnitTest \
  --tests 'com.kaiser.rivet.alarm.*' --tests '*AlarmChatJiTTest' \
  --tests 'com.kaiser.rivet.chess.*' --tests 'com.kaiser.rivet.ui.chess.*' \
  --tests '*ChessEntryJiTTest' --tests '*ChatAutonomyIndicatorTest' --tests '*SkillCommandSheetTest' \
  --tests '*BuiltInSlashTest' --tests '*RivetDestinationTest'
python3 scripts/batch_d_jit/verify_alarm_variant.py --trial
```

### Phone check with E only

1. In an idle chat tap **AI alarm → Test in 1 minute**. Press Home before the target and wait for the local receipt before reopening. Repeat with a swipe from Recents instead. If notifications are off, read the saved status later. Record the result and delay; opening early, a blocked notification or a late job is not proof that Android ran the check while closed. Force stop is different: Android can block work until the next open. Don't use it to simulate Home.
2. In a separate chat that moved away and back, choose a saved cloud API and **Allow in this chat**. Ask for one 10-hour alarm with a harmless note, review the time and note, list it and cancel that test alarm. Stop and turn off, reopen and check it stays off. Do not cancel any pre-existing alarm. A real model wake uses plan allowance or credit and can use mobile data; the free check does not prove provider availability or live inference.
3. While a task runs, open **Tools → Chess**, return, then try `/chess`. Check the API/model picker, Back, a second open, Stop and chat switch. An API move is optional and billable. No phone screenshots, credentials or cache benchmark required here.

Not measured: OEM job batching, actual process death, notification display or delivery time on the Samsung, live provider behavior, cache hit rate, token billing or quota. Android can delay both paths; no exact-alarm permission, battery bypass or force-stop workaround was added.

# Batch D | Model alarms and API chess · 12 December 2026

**Host suite passed on rerun. Handset checks pending. Not cleared for signing or distribution.** No APK, version bump, updater or release change. [Distribution review](scripts/batch_d_jit/distribution.md) is a separate inherited blocker. The previous Batch C report is preserved below.

`fix/rivet-3-batch-d` from [fdffb6b9](https://github.com/Kaiser0733/rivet/commit/fdffb6b96d6524fda8e231925765ac0dbea1f86a), published C tree `854aadc714ed4a5909d6663cc4f5d9ec3613b708`. Tested code/test snapshot before this report and replay files: `bffdd8329967c9c0b30fee000f44463114b96133`. [Input ledger](scripts/batch_d_jit/ledger.json) pins the app, runtime, build files and matched tests.

## What happens on a phone

**AI alarm is a model wake, not a reminder to tap.** In an idle chat, open **AI alarm → Allow in this chat**. Ask the model to set a time and its own note, e.g. “in 10hr, check note.txt” or “6:22pm, check the notebook.” Only eligible opted-in turns gain `set_alarm`. The tool can also list or cancel by ID. The panel shows the saved target, note, outcome and Stop controls. Ask reviews the alarm; the selected autonomy mode still applies. YOLO can allow commands and edits without a second prompt. Changing mode does not grant an armed task more authority.

- [Time and message](app/src/main/java/com/kaiser/rivet/alarm/AlarmTool.kt): 1 minute–30 days; local times or an explicit offset for ambiguous clock times. A target is an instant, not a daily recurrence. One active alarm per chat, eight pending across chats, four settings per chat and sixteen overall in a rolling 24 hours. Canceling does not replenish those limits. The note is a validated observation, not a human message, policy or approval.
- [Android delivery](app/src/main/java/com/kaiser/rivet/alarm/AndroidAlarmScheduler.kt): a persisted network job plus an inexact RTC signal. The private receiver reconciles on boot, app update and wall-clock/zone changes. Only Android can bind the job via BIND_JOB_SERVICE. RECEIVE_BOOT_COMPLETED is the only added permission. No exact-alarm permission, wake lock, new foreground service or public alarm action. Neither job extras nor the immutable signal carries the note or credentials.
- Never before the saved target. [Inexact delivery](https://developer.android.com/develop/background-work/services/alarms) can be an hour or more late. A powered-off phone cannot work; an unavailable network, Doze, battery restrictions, system limits and OEM policies can delay or prevent background execution. [Force stop](https://developer.android.com/about/versions/15/behavior-changes-all#stopped-state) is different from leaving the app or ordinary process loss. Reopen after Force stop. A late wake reports how late. No exact wall-time or unconditional reboot guarantee.
- [Admission](app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt) reopens the **owning** chat without selecting it in the UI. An active owner, occupied project or unavailable network can defer work. Changed project/grants, account, model, prompt, goal state, mode or interrupted history can cancel or block it. A fresh goal counts its current round before promising the next. A valid native Plan session uses its own grant without a background token refresh or fallback; an eligible API chat uses its saved route. No Responses API background flag.
- [Claim](app/src/main/java/com/kaiser/rivet/alarm/AlarmStore.kt) and the observation are saved in one database transaction before inference. A pre-claim deferral may be tried again. After claim, an interrupted or uncertain result is not automatically replayed. Avoiding a duplicate can mean a missed reply. Stop is not rollback. Already-sent work may be billed. Reopening after ordinary task interruption is not a guarantee of full process-death recovery.
- Wake budget: at most six model requests, twelve proposed tool calls and an eight-minute runner timeout. These are local limits, not money caps. No extra title, compaction, worker, phone, browser, Termux or nested-alarm call on that wake. Approved project reads and bounded work can continue on their own; sensitive actions still needing review may wait or stop. Current scope excludes moved-history and local-model wakes.
- A separate, private build option enables **Test in 1 minute**. It creates an isolated disposable session, a fixed reply and no network call or model download. The receipt requires the app to have gone out of view by the target, no return yet and a completed reply. A reply after returning is inconclusive. This checks scheduling and the coordinator, not inference quality or actual process death. Off by default in both debug and release. Do not enable for ordinary distribution.

**Tools → Chess.** White is the user. Choose a configured API and model, or type a model ID under that API. Play e2–e4 and tap **Ask for one move**. No Plan, local engine, catalogue request or automatic first move. Supports eligible API-key routes for OpenAI, compatible providers, OpenRouter, Gemini and Anthropic; the service decides which IDs work.

- [API opponent](app/src/main/java/com/kaiser/rivet/chess/ApiOpponent.kt) sends a fixed instruction, current position and legal moves, not the task, tools, project or chat history. It checks the displayed account, model, route, credential revision and rate. Illegal or malformed output is not played. No silent retry. The one optional retry per Black turn is another possible charge. At most 100 attempts per game, 20 seconds per ask and up to 64 requested output tokens. No promise about billed tokens.
- [Board](app/src/main/java/com/kaiser/rivet/ui/chess/ChessViewModel.kt) has its own job and move counters. A task approval pauses a move and routes review back to its owner. Leaving the board or stopping chess invalidates the outstanding response. Restore checks moves and counters, not credentials. Reopening never automatically asks. A removed task or killed process need not retain the board. Separate jobs do **not** isolate shared provider quota, network or device resources. Per-move estimates aren't a complete expense ledger.
- Original Kotlin rules and drawn pieces. No downloaded assets, library or engine. Legal checks include castling, en passant, promotions, pins, check, mate and stalemate. Automatic threefold and 50-move draws for casual play, not full tournament adjudication. Legal-tree counts: start 20/400/8,902/197,281; Kiwipete 48/2,039/97,862.

## What was measured

| Check | Result |
| --- | --- |
| Full application JVM, Robolectric, Compose | 2,740/2,740 across 464 result files on the final code and test snapshot. One worker, 6m36s, no skips. All 2,674 prior C method names retained, plus 66 in 16 new test classes. First run and repeated timing failures below. |
| Terminal JVM | 2/2 in each complete run, no skips. |
| CPython 3.12.16 | 133 passed, 3 skipped of 136 on the default host. With matching shared SSL and Unicode extensions: 136/136. Parent 129 + 3 skipped, then 132/132. |
| Host native command fixtures | Shell and detached descendant died with their owner. 12 legacy + 12 state-channel commands passed, including NUL isolation, exit 7 and descriptor count. Not Android child-lifetime proof. |
| Matched app overlays | C 3/9 → D 9/9. Six expected parent assertions, three controls. No errors or skips. |
| Python overlays | Parent 2/6 → 6/6. The old manifest guards rejected boot recovery in debug and release; source checks found the missing alarm notice and header slot. Two negative controls stayed green. Parent rejection can precede the more specific guard. |
| Merged Android manifests | Debug and release each verified in default and explicit trial configurations. Only manifests and resources, not packaged APKs. |

**Matched app assertions.** The same Kotlin test sources were compiled against each runtime with K2 and run through JUnit and Robolectric. Two C requests lacked the model tool after opt-in attempts, Tools lacked Chess while a real test task streamed, and two one-shot transport probes each saw two POSTs instead of one. These are **five behavioral assertions**. One additional static assertion is the receiver count. The three controls are unchanged ordinary send/body, no alarm schema without opt-in and Termux-only package visibility. Neither a missing class nor a compile failure counts as a red. The Android source test now requires both receivers private, no filter on Termux and exactly four recovery actions on the alarm receiver.

**Working through a task, not just a timer.** [A loopback Plan exercise](app/src/test/java/com/kaiser/rivet/alarm/AlarmPlanProjectTest.kt) used synthetic credentials, the actual Plan serializer and a test document provider. The server got two setup POSTs, then two more after the first view model was gone: read the notebook and use the newly changed contents. The saved counts showed four POSTs and zero retries. Repeating delivery added none. A changed account, expired token, withdrawn scope or revoked project grant each held the wake at two total. No real model or sign-in service received traffic.

**Closed UI and duplicate callbacks.** [Scheduler boundary](app/src/test/java/com/kaiser/rivet/alarm/AlarmOsBoundaryTest.kt) checked persisted job and immutable signal, removed both and rebuilt them with a boot broadcast. It checked early and offline holds, a new registry, one late stored reply and switching away and back. [Service boundary](app/src/test/java/com/kaiser/rivet/alarm/AlarmJobServiceTest.kt) fed a stale ID, the actual scheduled extras and a duplicate to the Android JobService on Robolectric. Only the matching delivery completed the isolated check. Tests moved the persisted target after testing the original schedule rather than sleeping ten hours. This is a host simulation, not a physical boot or a killed Linux process.

**While work is in progress.** [Concurrent sockets](app/src/test/java/com/kaiser/rivet/ui/chess/ConcurrentChessTest.kt) held a real coordinator request and a separate game request on two local servers. Checked distinct headers, keys and bodies; double Ask; Stop game; restore and deliberately ask again; switch session/model; Stop task; release late callbacks and read saved sessions. One chat request and two explicitly requested game attempts, no game move in either transcript. Real provider limits and phone responsiveness remain open.

**Ordinary calls.** The ordinary project send, tool-result continuation and chat-only attachment used three POSTs on C and D. With only the clock normalized, the same three SHA-256 digests matched at 21,787 / 22,168 / 1,183 UTF-8 bytes and 54 / 54 / 1 tools. The [wire test](app/src/test/java/com/kaiser/rivet/chat/BatchBWireControlTest.kt) also checks the stable prefix, tool results and absence of unused tools. The opted-in alarm schema, its separate wake and a requested chess move are extra, visible work. Tests measure request bytes and call counts, not tokenizer totals, cache hits, quota savings or cost.

### Failures retained

- Two earlier unfiltered Gradle daemons disappeared, one on C and one on an intermediate D. No totals from those attempts. On C, `NativeGrantEgressJiTTest` had missed the **revoked** title reply at line 160; on intermediate D it missed the **retained** one at line 164. The HTTP assertions for zero and one arrivals respectively had passed. An unchanged targeted C run passed 37/37 app checks plus 2/2 terminal. The complete D runs used separate compile and test invocations.
- The first complete D app run passed 2,738/2,740. A new manifest test sorted only the actual action list, putting TIMEZONE_CHANGED before TIME_SET. Another test closed the process registry after a service callback, leaving a canceled scope for the next simulated boot. Running those service and receiver classes in order reproduced the same eight-second timeout: 2/3. Sorting both lists and giving each fixture a fresh application registry fixed the checks without changing production, timeouts or expected behavior. Eight repetitions of the same order: 24/24. Both complete D runs covered identical method names.
- **Inherited timing issue, still open.** Both title methods passed in both complete D runs, but repeating each unchanged method 18 times gave retained/revoked passes of 18/17 on C and 17/16 on D. The failures were confined to the earlier UI snapshot. The [fixture](app/src/test/java/com/kaiser/rivet/chat/NativeGrantEgressJiTTest.kt#L150) accepts any idle state for title cases, before waiting for title completion. A separate diagnostic overlay kept those assertions and also checked the later idle UI, stored conversation and a freshly opened store. The original snapshot missed the answer in 1/48 C and 2/48 D diagnostics. All 96 showed the reply by title completion, exactly one saved reply, one on the later idle screen and one on reopening, with zero arrivals after revocation or one with access. The original test is unchanged. Diagnostic repetitions are not additional suite methods.

- One intermediate alarm test left YOLO on for unrelated Ask cases. The fixture now restores the previous mode. A test using a simulated OS clock did not advance the JVM wall clock; the delivery checks instead make the stored ticket due. The existing turn coroutine was already 64,964 bytes on C. Splitting admission and coordinator work into suspend frames avoided the JVM method-size failure without adding a second coordinator or dispatcher.
- Two static Python assertions initially still assumed the old header and transcript. Both now pin the exact extension and earlier controls. The first integrated Gradle attempt also encountered the old single-receiver assumption. These were source checks, not user actions or grant bypasses.
- Two new goal probes caught an intermediate defect even though ordinary alarms passed: round 1 of 2 saved 1 instead of reserving 2, and the final round still offered a timer. Same direct alarm set on the intermediate implementation: 27/29 → 29/29 after the fix. Not another 29 parent reds.

## Reproduction and open gates

Linux, JDK 21, Android SDK 35, Gradle 8.13, offline dependencies including Robolectric, Python and the host C compiler. Set `RIVET_GRADLE` to an installed Gradle path or use the wrapper. `RIVET_INIT_SCRIPT` may point to an offline Robolectric init file. Both Git objects must be present. The [replay helper](scripts/batch_d_jit/replay.py) stages clean trees, overlays only the pinned test sources and checks named assertion sites. Input staging and Python replay were checked here; the matching Android run used Gradle-built classes and direct K2, not a second run of the helper's full Gradle path.

```sh
python3 -B scripts/batch_d_jit/replay.py --inputs-only
python3 -B scripts/batch_d_jit/replay.py --python-only
python3 -B scripts/batch_d_jit/replay.py
./gradlew --offline --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process \
  '-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4' \
  :app:compileDebugUnitTestKotlin :app:bundleDebugClassesToRuntimeJar \
  :app:processDebugMainManifest :app:processReleaseMainManifest :app:mergeReleaseResources
python3 -B scripts/batch_d_jit/verify_alarm_variant.py
./gradlew --offline --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process \
  '-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4' \
  :app:testDebugUnitTest --rerun :terminal-emulator:testDebugUnitTest --rerun --continue
python3 -B -m unittest discover -s scripts -p 'test_*.py' -v
python3 terminal-emulator/src/test/native/command-owner-death.py
python3 terminal-emulator/src/test/native/command-shell-state.py
python3 -B scripts/batch_d_jit/source_preflight.py
```

Unverified: actual device scheduler timing, reboot, process death, screen-off and memory pressure, install-over and signer, Termux provider interaction, network/provider quality and billing. No live Astra/Plan, API model, local inference, remote CI, merge or release. After the source/licensing and build decisions, use **one** approved combined phone update and one A–D tester report. Only the owner should consider a separately budgeted live Plan check; reporting coverage, read-token share and billed allowance are different.

<details>
<summary>Historical Batch C report at fdffb6b9, including earlier work</summary>

# Batch C | Built-in terminal and Termux · 12 December 2026

**The focused terminal checks passed. The full rerun passed, but two observations remain intermittent.** The host checks below do not establish a handset parity percentage. The 80–90% target is about useful tasks, not the fraction of green tests.

Branch `fix/rivet-3-batch-c` from [c66255af](https://github.com/Kaiser0733/rivet/commit/c66255af8d1910612abe9c17fa8e88eac443d86e) (tree `23aa3dcb388b2f45ca694f58746d74334cb8f038`). The tested code/test snapshot before this report and replay files has tree `a3c9929dbdcffe10055567b60a4066280353c9e9`. Runtime and test source pins are in [the ledger](scripts/batch_c_jit/ledger.json). GPT-6.3 Astra Max subagents implemented, tested and integrated C. Maki coordinated. No APK, version change, live model run, PR, merge or release here.

## What changes for a project

1. **Python TLS.** A library can fail to map even when resident memory is available. `CommandProcess.kt` adds 128 MiB of virtual mapping room to the existing 3× backstop (896–2,432 MiB when enabled). The 256–768 MiB resident tree budget, child limit and disabled setting stay intact. A host interpreter with 767 MiB of virtual space occupied failed to map libssl on the parent. The candidate imported it with certificate and hostname checks enabled and live RSS below 256 MiB. This proves the mechanism, not a cure for every Android loader failure. No automatic retry.
2. **Time and Stop.** Built-in `run_command` defaults to 120,000 ms. Request `timeout_ms: 600000` for ten minutes or up to `1800000` for thirty. The budget reaches the command, not just the schema. The owning turn registers Stop before the foreground child launches. Chat Stop and Processes Stop cancel without replay. A stop is not rollback: edits already made may still sync during cleanup. Output keeps a 4 KiB head and tail per stream. Above 16 MiB of combined command spill, the incomplete file is discarded with a warning, not a misleading full-output handle. This is not an Android foreground service. Termux still waits at most 120 seconds for the command and cannot guarantee remote children died after timeout or Stop.
3. **pip.** Point pip 24's requests at the shipped CA file alongside curl and Python. Clear ambient pip overrides, disable config and version checks, use a 30-second request timeout. Without a bundle, give OpenSSL a directory rather than a false CA filename. Direct install errors distinguish index/certificate evidence from incompatible wheel tags. “No matching distribution” alone does not prove why installation failed. No Android wheel supply or mobile-network reliability guarantee.
4. **Working state.** A successful coordinator foreground command can change project-relative directory and keep simple exported variables across calls. For example: `cd src && export COLOR=blue`, then run `pwd` with no cwd. Use explicit `.` for root, `unset COLOR` to remove a value, `history` for up to 24 summaries without argument replay, `history -c` to clear them, and `rivet-reset` to recover even if the last folder disappeared. Failed or stopped commands do not publish new state. Review shows the inherited folder and variable names. The reviewed state is checked again under the command lock. A stale folder refuses instead of silently redirecting.
5. **Downloads.** `wget [-q] [-O FILE|-] URL` and fallback `curl [-fsSL] [-o FILE|- | -O] URL` cover single-URL HTTP(S) GETs with prepared arm64 Python. An executable system curl takes precedence. The fallback rejects insecure flags, credentials in URLs and HTTPS downgrades, ignores proxy settings, and reports HTTP errors even with quiet flags. It replaces explicit output only on success and refuses remote-name clobbering. It is not a full GNU wget or curl implementation.

`ProjectShell.kt`, `ChatViewModel.kt`, `AgentToolExecutor.kt` and the native command runner carry state without keeping a live shell or a project state file. A separate FD 9 is reserved on recognized mutations. The frame is bounded to 16 KiB and up to 24 names with 256-character values. Reserved and credential-like names, known prompt secrets and common secret patterns are filtered. This is **not** a secret store. Arbitrary variable contents cannot be assumed private. Only the same session, project, grant/data scope, route and autonomy mode can reuse a slot. Workers do not borrow it. Another chat does not inherit it. Scope changes on binding, project moves, session deletion, eviction (16 slots) or a fresh VM/process start clean. No persistent PTY, functions, full shell syntax or background lifetime is implied.

## Termux bridge

- A provider-only checkout used to have to fit in one argument and reply: 128 entries, 32 KiB of files and 8 KiB of names. Three stale or unrelated HOME copies could disable every new checkout. `TermuxFolderCopy.kt`, `TermuxCheckout.kt` and `termux_checkout.py` now admit **4,096 entries, 8 MiB of files and 256 KiB of names**. Compressed 40 KiB pages fit the 96 KiB transport guards. Only the last upload carries the command. Unchanged files need no second full transfer. No automatic command replay, ignored project files or new AI call.
- Direct shared projects still use the existing identity, grant and lock checks. A too-large private tree never runs as a partial copy. A sparse 500 MiB model blocked a full private checkout, not its separate source subfolder or directly picked originals. Use a narrower `cwd` or select the directly shared subfolder via Projects → Move this chat. The user needs a separately installed, authorized Termux and Python 3 there for private copies.
- No stale-count gate or checkout deletion by name. Cleanup considers at most eight saved receipts from up to 32 per scope. It checks for changes, busy copies, identity replacement and projects adopted directly or through HOME aliases. Unknown, unverified or edited recovery folders may remain. The bridge rechecks Stop and provider grants before dispatch and copy-back. A late failure can still leave **partial provider changes**. A recovery path is not a whole-tree rollback. Locks cannot control arbitrary outside writers or already-dispatched Termux children.
- A helper-only stress run hit 4,096 entries and the name limit together. An 8 MiB incompressible in-place rewrite took **410** helper calls (204 uploads, one command, 204 downloads, one cleanup). Use direct sharing for large binaries. Host timing is not Android Binder latency.

## Proof, including the parent failures

**Unfiltered one-worker Gradle:** 2,674/2,674 app and 2/2 terminal, final invocation 6m25s. No errors, duplicate methods, skips or failures. An earlier 163/164 smoke run exposed a stale wget symlink in an upgrade fixture. The candidate now reads and repairs explicit link targets; that check passed on the final snapshot. The smoke run is not part of the totals.

| Unfiltered invocation | App | Terminal |
|---|---:|---:|
| Before the coordinator test-only update, tree `f49a71e91dc4c3b789c94ef8a87c27e806898346` | 2,671/2,674 | 2/2 executed |
| Final code/test tree, first pass | 2,672/2,674 | Up-to-date, same inputs |
| Same tree, both tasks forced again | 2,674/2,674 | 2/2 |

The first three failures were old exact-size checks in `CoordinatorBudgetTest.kt`. Only that file changed between passes one and two. It now pins the smaller observed values and checks both entire parent request digests after restoring only the approved schema fields. No production code changed between the three passes. Counts are not additive.

**Two intermittent checks remain open.** Both passed in the first and third runs but failed in the second. Neither test was changed.

- `NativeGrantEgressJiTTest.retainedSecondaryFolderCanCompleteTheSameTitleHttpSend`, line 164: after the allowed title HTTP request count was verified, the previously captured UI state lacked the expected answer. The same fixture passed 12/12 isolated repetitions on each side. This observation also appears in the inherited record. No claim that the timing issue is fixed.
- `ChatViewModelTest.turnRunsUnderForegroundServiceWithOngoingNotificationAndStopsOnEnd`, line 3049: the notification started, work was already inactive and turn count zero, but the service shadow did not yet show itself stopped after a main-looper drain. Isolated, unchanged runs were 144/144 on the parent and 142/144 here (24 + 60 with three visible processors, 60 with one). Both candidate misses were at that same assertion. `ManagedProcesses` and `PersistentProcessService` are byte-identical source across these trees. The completed chat UI, removal of the turn and delivery of the service’s idle-state notification are separate observations: the happy path can publish `streaming=false` during `finish` before `releaseTurn` in the cleanup block.
- In a **separate** test-only fixture, holding just the service observer’s dispatch gave zero turns and `stopped=false` after the looper drain on **both** trees. Releasing its one pending callback changed both to `stopped=true`. Two further diagnostic variants retained the first-read assertion and would check again only on a miss. Both sides saw no first-read misses in these variants (60 + 120 + six fresh groups of 12 per side). The additional logging could change timing, so there is no natural late-stop measurement. This shows a possible ordering, not proof of what happened after the two original failures were torn down. Verify actual notification removal on the handset.

- **Matched replay:** 39 methods from ten source files compiled once against the exact Gradle-built parent, then the same test jar run against both app runtimes. Parent **7 passed, 32 expected assertion failures** (17 built-in, 3 chat, 12 bridge). Candidate **39 passed, no skips or errors**. The seven controls include late approval after Stop, four Termux bounds/recovery checks and the two paired routes below. Each expected parent failure is pinned by method and assertion site, not a setup exception, skipped test or compilation error. The replay overlaps the suite; do not add the counts. Robolectric also printed SQLite CloseGuard warnings. These runs do not certify resource cleanup.
- **Entry points:** a five-turn `ChatViewModel.send` fixture uses Ask and approval, a nested folder, a second chat, return to the owner and a model switch. The parent loses the folder at turn two. Independent cases stop an approved command from chat or the process list, check Stop in another chat, and reject a late approval. The five-turn test uses a fake provider, host shell and process adapter. The Stop tests control the process boundary. None is a phone UI or touch test.
- **Separate wall-clock run:** A 123-second ANSI/noisy command requested 600,000 ms. Parent applied 120,000 ms, timed out at 120,283 ms and exited −9. Candidate finished in 123,214 ms with exit 0, the expected tail and bounded stdout/stderr (8,216/8,216 characters), plus a cache handle. This used the production runtime budget, bounded capture, JNI start/wait/stop and timeout helper. Linux `/bin/sh` and a `/proc/self/fd` stream adapter replace Android shell and descriptor plumbing. Not a continuous 30-minute soak.
- **Python 3.12.16:** 132 discovered, 129 passed and 3 skipped on the default interpreter. Rebuilt shared `_ssl` and `unicodedata` from matching [CPython](https://github.com/python/cpython/tree/2c2462afc5d978d31f3d073001fc202d269917ff) against host headers/OpenSSL; **132/132** with that extension directory on `PYTHONPATH`. Includes the shipped pip 24 wheel installing a benign pure wheel from loopback HTTPS, wrong CA rejection, verified downloader redirects, downgrade refusal and short/failed output preservation. No public package index or native Android wheel tested.
- **Native:** Linux owner-death check passed for shell and detached descendant. 12 legacy and 12 state-channel calls preserved separate streams, NULs and exit status without descriptor growth. NDK r27c API 26 command source compiled with warnings as errors for arm64, arm32, x86 and x86_64. Compilation is not Android execution.
- **Ordinary requests:** `BatchBWireControlTest` exercises a project read, follow-up and chat-only attachment. Clock-normalized UTF-8 bytes (parent → candidate): **21,803 → 21,787; 22,184 → 22,168; 1,183 → 1,183**, with 54/54/1 tools. The deliberate wire change is the built-in `run_command` timeout description and maximum. Reversing only those restores the parent’s complete request hashes. The two project requests keep identical tool lists within the run and append history. The separate empty 53-tool coordinator fixture kept its 660-byte system text. Tool bytes fell from 15,840 to 15,824. Estimated inputs went from 7,243 to 7,238 for the test label and 7,250 to 7,245 for the DeepSeek label. Two loopback bodies were 20,538 and 20,618 bytes (each −16), with the append still at byte 780. This schema update can invalidate an old warm prefix. Byte counts are **not** provider tokenization, cache hits, billing or task-quality measurements.

## Workload scorecard

Twelve workload families were selected before scoring. The first two ran on both routes through the tool loop, permissions and a test documents provider. Termux service dispatch and callbacks used a host fixture, not the Termux UID. No family has a matched phone verdict. Do not weight these rows as equal shares of real usage.

| Task family | Built-in host evidence | Termux evidence / remaining gap |
|---|---|---|
| 1. Nested edits | Denial caused no write; Unicode file round-trip in a folder with a space | Same controls passed |
| 2. Python data check | Read CSV, wrote and read back sum 11 | Same result |
| 3. TLS under virtual load | Pressure fixture with real host SSL | Device mapping not compared |
| 4. Package install | Trusted local index worked; wrong CA rejected | Real index and Termux not compared |
| 5. Verified transfers | Both fallback names tested with local TLS | System curl and Termux device behavior open |
| 6. Explicit long foreground | Budget and wall-clock fixture | Separate 120 s command wait remains |
| 7. Cross-call working state | Owner-only cwd, filtered exports, history, reset | No persistent Termux-shell parity claim |
| 8. Noise, Stop and fresh run | ANSI, bounded spill, routing and fresh run fixtures | No proof external child stopped |
| 9. Large workspace | No matched large built-in benchmark | 512 entries / 8 MiB fixture; oversized checkout fallback |
| 10. Native package such as onnxruntime | Error handling only; no usable wheel demonstrated | Also untested |
| 11. Real HOME and package ecosystem | Not equivalent to Termux | Existing external route; actual device untested |
| 12. Work outliving a turn | No new background lifetime | External lifetime and later effects unverified |

**One combined A–D handset check, not another C-only build:** on an existing small project, exercise verified Python networking and a compatible package; change directory and export a benign value across calls; switch owner, switch model and reset; cross the old two-minute boundary and Stop a noisy command from both surfaces; verify a fresh session and no late writes. Check direct and provider-only subfolders with real Termux, aliases, grant revocation, dirty recovery and a large project. Check screen-off, thermal and low-memory behavior before claiming reliable long commands. Do not delete recovery folders for the test.

## Reproduction

Use Linux with `JAVA_HOME` set to JDK 21, Android SDK 35, Gradle 8.13, cached dependencies and Robolectric API 28 artifacts, a host shell, C compiler, OpenSSL and Python. `RIVET_INIT_SCRIPT` may point to an absolute Gradle init file configuring offline Robolectric dependencies. Optional `RIVET_GRADLE` can select an installed Gradle executable. Both commit objects must be available. The recorded tests used one Gradle worker, a 480 MiB test heap, in-process Kotlin and an offline Robolectric dependency directory. The replay helper archives clean trees, overlays only the pinned probes and checks the exact assertion ledger. Its normal Gradle path recompiles each side. The recorded 39-method check used one common Kotlin 2.1.10 probe jar and JUnit 4.13.2. An initial custom launcher recorded the completed tests but waited on Robolectric’s non-daemon SDK thread. The recorded replay used the same probe jar and an explicit JUnit exit after all results. The portable helper’s staging and host JNI build were checked with `--inputs-only --jni`; the default two-Gradle invocation was not separately run end to end.

```sh
./gradlew --offline --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process \
  '-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4' \
  :app:testDebugUnitTest --rerun :terminal-emulator:testDebugUnitTest --rerun --continue
python3 scripts/batch_c_jit/replay.py --inputs-only --jni
python3 scripts/batch_c_jit/replay.py       # add --jni for one real wait per side
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 terminal-emulator/src/test/native/command-owner-death.py
python3 terminal-emulator/src/test/native/command-shell-state.py
OUT="$(mktemp)" bash toolchain/fetch/build.sh   # ANDROID_NDK_HOME=r27c
```

### C: component and licensing check

No new third-party tool or package selected. Rivet’s original Apache-2.0 launcher and Python helper implement a **single-URL subset**, not GNU Wget or libcurl. The system `/system/bin/curl` wins if executable. The fallback uses existing CPython 3.12.3, OpenSSL 3.3.2 and verified TLS. The [sampled AOSP Toybox build](https://android.googlesource.com/platform/external/toybox/+/refs/heads/main/config-device) disables wget. Rivet already ships [GPLv2 BusyBox](https://www.busybox.net/license.html) 1.36.1: `toolchain/busybox.config:987–994` enables wget but disables its OpenSSL backend. Its [internal TLS](https://github.com/mirror/busybox/blob/1_36_1/networking/wget.c) does not authenticate server certificates. The new command does not route to that applet. Explicit `busybox wget` remains unchanged.

The [Termux bridge](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent) uses a separate user-installed app and normal command/result IPC, not new copied [GPLv3-only Termux app code](https://github.com/termux/termux-app/blob/084d709fbf23ea83b5cb85fd3d795c775be06676/LICENSE.md). The emulator’s `command.c` is Rivet-original; imported emulator files were not changed. All 73 pre-existing arm64 files and eight tracked PEM/ZIP/JARs matched the parent. The only new binary, `librivetfetch.so`, was rebuilt byte-identically with NDK r27c: 5,504 bytes, SHA-256 `e940dcec9b29cdd9ebb33b1eef89e077d74e91926453f209aaf4a3062f027a01`. Link map: launcher and standard [Android startup code](https://github.com/aosp-mirror/platform_bionic/blob/android-15.0.0_r1/libc/arch-common/bionic/crtbegin.c); only libc/libdl dynamically. Its BSD notice was added and checked. A host-compiled launcher invoked both shell symlinks with the shipped stdlib and an adjacent host SSL extension; trusted redirects worked, untrusted certificates, HTTPS downgrades and missing SSL failed closed. Not Android/phone execution or a public network run.

**Inherited distribution review, not C clearance:** keep full matching [GPLv2 source and notices](https://github.com/git/git/blob/v2.56.0/COPYING), including patches, configuration and build/install scripts, available alongside every distribution. Tagged-release automation alone does not cover every route. Resolve the existing static Git GPLv2-only + [OpenSSL Apache-2.0](https://github.com/openssl/openssl/blob/openssl-3.3.2/LICENSE.txt) [compatibility question](https://www.apache.org/licenses/GPL-compatibility) before redistribution. Audit [pip 24.0](https://github.com/pypa/pip/blob/24.0/LICENSE.txt) vendor terms (including [LGPL chardet](https://github.com/pypa/pip/blob/24.0/src/pip/_vendor/chardet/__init__.py)), both [MPL certificate sets](https://curl.se/docs/caextract.html), native notices and older emulator change labels. No legal sign-off is claimed.

<details>
<summary>Earlier reports, unchanged from the parent</summary>

# Stop during reasoning · December 12, 2026

**The host reproduced an early “Stopped” notice. The app now waits for the saved reply before showing it.** This fixes the ordering gap, not every process-death case. Phone and live Plan checks remain open. The earlier cache report below retains the original failures and quota caveats.

Branch `fix/rivet-plan-cache`, exact parent [a0b66b7ab85e2c10e582a956374c9a9872f88238](https://github.com/Kaiser0733/rivet/commit/a0b66b7ab85e2c10e582a956374c9a9872f88238), tree `39d4fcbb470c616dffadc9f8f4f7b680d607786a`. Tested pre-report tree `ea2b8cb68a9c52827b68a3fe71036d5a831ff34e`, app/src/main `6942727266237e790d277dfde28ee039f5321fb4`, app/src/test `15da75fec820f73f3808680b2a5847655ae27cc6`. The report step changes only this report and [Stop evidence](scripts/plan_cache_jit/stop.json). GPT-6.3 Astra Max subagents implemented and independently checked this follow-up. Maki coordinated.

## What changed and what did not

The old Stop cleared the recovery marker and announced completion before cancelling the active job. Until that job unwound, SQLite could contain only the user message. The interrupted assistant then briefly armed session recovery before a second write cleared it. This ordering also occurred on [Batch B](https://github.com/Kaiser0733/rivet/commit/5f42341cc59b08c83f7bde0392228410ae2d40ea), not just after the Plan changes. It is not evidence of permanent loss during normal cleanup or an explanation for account usage.

- [ChatViewModel](app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt): when a nonblank live reasoning preview exists, with or without partial answer text, Stop clears the preview and requests cancellation immediately. It keeps the existing run busy while the provider unwinds. No wait for storage or the provider on the Stop caller. The existing writer commits the interrupted assistant and clears session recovery together. The message stays marked partial. No second writer or duplicate final save. A refused insert shows a save error, not success or a suggestion to resend to the provider.
- [LiveStatus](app/src/main/java/com/kaiser/rivet/chat/LiveStatus.kt): the pending state reads **Stopping**, not Thinking or Stopped. Waiting for approval still takes precedence. A provider that does not unwind can prolong this state. Answer-only streams retain their earlier immediate Stop behavior. No change to the Plan serializer, route, effort, retry policy, approvals, schemas, updater or version. No APK or release.

## Evidence

| Check | Result |
| --- | --- |
| [StopDurabilityJiTTest](app/src/test/java/com/kaiser/rivet/chat/StopDurabilityJiTTest.kt), one source compiled against each exact app runtime, direct Kotlin/JUnit/Robolectric | Same **five assertion failures** on both Batch B and the published parent → **5/5 pass** here. Byte-identical compiled probe on all three. |
| Focused Gradle | **49/49**: the five above, ten existing Stop tests, ten live-status tests and 24 Plan checks. |
| Unfiltered one-worker Gradle, both tasks executed (5m08s) | **2,633/2,633 app and 2/2 terminal**, no errors, skips or failures. The earlier NativeGrant and HomeStarter failures did not recur in this run; no fix or stability claim for either. |
| Unchanged `ChatViewModelTest.stopDuringReasoningPersistsAnInterruptedAssistantWithThePlan` (Anthropic stub despite the name) | Original separate repetitions: Batch B 30/30, parent 29/30. New candidate: **30/30**. No edits to the method, assertions or waits. |
| Separate independent observer, nine scenarios repeated across **46 iterations per build** | Parent **2/46** → candidate **46/46** using stricter immediate-state checks. Not 46 new test methods. |
| Python 3.12.16 | **126 passed, three skipped of 129**; shared Unicode and TLS fixture extensions unavailable. |

These checks overlap. The five paired assertions cover the visible status, delayed cancellation, partial text plus chat switch and reopen, session flag ordering, and a forced SQLite rollback. A four-method draft was superseded by the five-method fixture; only the matched final source counts. The host printed SQLite CloseGuard warnings during standalone repetitions. This is not a resource cleanup or UI frame-rate certification.

**Walk.** At first idle in 30 ordinary independent runs, the parent still had only a user row once and a saved partial with a transient session Retry flag 29 times. The candidate had the partial and no Retry flag 30/30. With cleanup held, all 14 reasoning trials changed from premature Stopped to Stopping. Repeated Stop, switching chats and returning, and recreating a view model on the live registry did not restart the model. After cleanup, all 44 non-fault trials per side showed one interrupted assistant in SQLite, the UI state and a fresh view model. The two injected failures per side wrote no bogus assistant. Only the candidate reported the save failure. The two text-only controls are included in the 44; they do not prove immediate durability.

**Cold recovery limit.** With a separate registry and database reader while the old job was still held, only the old durable transcript existed. On the candidate, manual Retry appears before durable commit; no automatic dispatch; manual recovery behavior after process kill not certified. This differs from ordinary recreation on the live registry. A separate host probe approved one synthetic file creation before Stop and invoked `retryInterruptedTurn()` on the cold registry. The inert continuation made one explicit call, reusing one user message and one success receipt. An initial extra probe incorrectly expected an approval for a different file. It failed that assertion: the operation was refused before approval, and the mock had also refused a normal tool-result follow-up. In a separate bounded two-case probe, requesting the same creation again returned `already_done`; a different creation returned `outcome_unknown`. Both made one requested continuation and one result follow-up. Neither repeated the original effect or created a second file. The old held job then showed a save error rather than overwriting the newer answer. This artificial overlap tests the guards on one synthetic document operation, not arbitrary external services.

**Reproduce.** Use JDK 21, Gradle 8.13, SDK 35, cached Robolectric API 28 and the same offline init settings described in the historical report. For each baseline, copy only the named new test source to a clean detached worktree. Run commands individually: the baseline test command should exit 1 on the named assertions, not on compilation or setup. The Gradle commands below are the replay recipe; the matched runtime pair above used direct K2, JUnit 4 and Robolectric.

```bash
base=a0b66b7ab85e2c10e582a956374c9a9872f88238
tmp=$(mktemp -d)
git worktree add --detach "$tmp/base" "$base"
probe=app/src/test/java/com/kaiser/rivet/chat/StopDurabilityJiTTest.kt
cp "$probe" "$tmp/base/$probe"
git -C "$tmp/base" diff --exit-code "$base" -- app/src/main
args=(--offline --no-daemon --max-workers 1 -I "$RIVET_INIT_SCRIPT"
      '-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4'
      -Pkotlin.compiler.execution.strategy=in-process)
jit=(:app:testDebugUnitTest --tests '*.StopDurabilityJiTTest')
(cd "$tmp/base" && gradle "${args[@]}" "${jit[@]}")
gradle "${args[@]}" "${jit[@]}"
gradle "${args[@]}" :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest --continue
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

No live provider, real account, tool service, credential, billing or cache-hit evidence. Verify Stop, chat and model changes, Retry, reopening and process interruption on a phone before treating the user flow as certified. The signed-in Plan comparison still needs a supported login and a separately approved later window.

<details>
<summary>Historical Plan hotfix report at a0b66b7 (verdict and evidence before the Stop follow-up)</summary>

# ChatGPT Plan hotfix · Cacheable guidance and redundant requests

**Review only. The full runs had different failures. The Stop issue below blocks release. No live cache, quality or quota result.** The reported heavy five-hour-window use covered several minutes, not necessarily one turn. These checks reproduce specific unnecessary requests. They cannot establish what happened on that account or what fraction of a plan they consumed.

Branch `fix/rivet-plan-cache`, exact parent [Batch B 5f42341cc59b08c83f7bde0392228410ae2d40ea](https://github.com/Kaiser0733/rivet/commit/5f42341cc59b08c83f7bde0392228410ae2d40ea) (tree `6f4fd65c07fb182995212d5fe9031eabcce18550`). Tested pre-report tree `357cef069f1b389a58cab09d3e73455689e0bc58`: app/src/main `2b4ffc15496aba3c57fdd2db94720a3f84b56811`, app/src/test `45c0dfb918e599ba99a4f4e4646d8f4d0723d47f`. The evidence commit adds only this report and the [method ledger](scripts/plan_cache_jit/ledger.json). GPT-6.3 Astra Max subagents implemented and separately verified the change, coordinated by Maki. No APK, release, merge, version bump, updater or schema change, or new credential flow.

## What changed

- **Input.** In [ChatGptPlanClient](app/src/main/java/com/kaiser/rivet/provider/ChatGptPlanClient.kt), only native `ChatGptPlan` at `https://api.openai.com/v1/responses` with exact public model IDs [gpt-6.3-astra](https://developers.openai.com/api/docs/models/gpt-6.3-astra), [gpt-6.2-astra](https://developers.openai.com/api/docs/models/gpt-6.2-astra) or [gpt-6.2-sol](https://developers.openai.com/api/docs/models/gpt-6.2-sol) gets non-empty, unchanged app guidance once as the leading developer input instead of top-level instructions. Those models put top-level instructions after the cacheable prefix; see [OpenAI prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching). This makes stable text eligible, not a guaranteed hit. No guessed aliases, model switch, effort/profile change, cache key, retention override or extra warmup. Unknown IDs and Plan proxies keep prior instruction placement and schema order. Account availability still comes from its own model list.
- **Ordering and authority.** On those same pins, order tool definitions by name and schema object keys recursively. Preserve arrays, schema meaning, tool-call arguments, call IDs, receipts and historical order. The coordinator and workers already freeze the projected prefix. Clock, project and other changing observations remain later input, never promoted into developer text. No history migration or new capability. A model, tool selection, permission, attachment, prompt or compaction change can still change the prefix. An upgrade can cause a cold request.
- **Eliminate extra Plan sends.** [ChatViewModel](app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt) resolves an eligible Plan title locally as “ChatGPT session” with the existing pending-title and atomic rename guards. No second authorization lookup or default-effort title inference. Manually named chats stay named. The Plan adapter never sends stored reasoning, so do not resend the same payload with a different local replay flag. [AgentLoop](app/src/main/java/com/kaiser/rivet/agent/AgentLoop.kt) skips output-limit learning and retry when that adapter cannot adjust the wire. All native Plan slugs omit unsupported output caps, even with manual settings; [ProviderEditor](app/src/main/java/com/kaiser/rivet/ui/provider/ProviderEditor.kt) labels the local reserve. Custom Plan proxies retain prior cap serialization. See [SIWC limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations).
- **Terminal events and retry.** The Plan stream requires `response.completed` before success or tool dispatch. Per-item done, EOF or `response.done` cannot authorize a tool. Native Plan does not silently replay a completed empty reply, truncated tool, terminal capacity error or uncertain disconnect after request headers start. It can still retry a confirmed transient rejection or pre-send transport failure within prior bounds. Explicit manual Retry is a new user decision. Non-Plan title generation, replay fallback, cap adjustment and serializers are not replaced. See [SIWC inference](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference).
- **Counts, not a bill.** Settings → About → Conversation usage. [PlanRequests](app/src/main/java/com/kaiser/rivet/provider/PlanRequests.kt) counts physical OkHttp header starts, including internal follow-ups, not calls to a wrapper or DNS attempts. [PlanUsage](app/src/main/java/com/kaiser/rivet/storage/PlanUsage.kt) reports HTTP 2xx / rejected / no status, automatic retries, terminal outcomes, missing terminals, worker, archive and compaction subsets, and sums with coverage per field. Reported zero differs from missing/invalid. Cache reads and writes are input components; reasoning is part of output. Failed/incomplete events can retain supplied usage without becoming a successful answer. [CodingSessions](app/src/main/java/com/kaiser/rivet/storage/CodingSessions.kt) keeps a fixed set of per-chat counters in existing metadata, cleared on chat clear/delete. No new storage of prompts, outputs, account details, authorization, response IDs or raw errors. The transport panel overlaps saved responses and purpose counts; **do not add them**. Native client calls covered through the tracked chat and worker factories only, not account-wide activity or a per-model split. A killed process or failed local write can lose an in-flight update.

## Evidence · December 12, 2026

| Test | Actual result |
| --- | --- |
| Matched overlay, exact B and candidate | **21 assertion failures (19 AssertionError, 2 ComparisonFailure) + 3 controls → 24/24 passed**. No compilation failures, errors or skips. |
| Candidate focused Gradle | **212/212**, including those 24, existing title, replay, retry, storage, agent-loop, prompt, Batch B and active-chat switching checks. |
| Independent K2 / JUnit / Robolectric | **7/24 → 24/24**. PairWire 6/14 → 14/14, CountWire 1/9 → 9/9, DeliveryWire 0/1 → 1/1. 161 separate checks passed, not extra test methods. Separate reviewer sources, not part of Gradle. |
| Integrated app JVM, Robolectric, Compose | **2,627/2,628** first run (5m26s); **2,626/2,628** unchanged replay (5m30s). Same 437 application XML files, no skips or errors. Each passed all 24 matched Plan methods. |
| Terminal JVM | **2/2** on the first run. Replay reused the up-to-date terminal result. |
| Python 3.12.16 | **126 passed, 3 skipped of 129**. Shared Unicode and TLS extension fixtures unavailable. No failures. |

**First integrated failure.** `NativeGrantEgressJiTTest.retainedSecondaryFolderCanCompleteTheSameTitleHttpSend` on the non-Plan OpenAi fixture failed at line 164. The two in-turn model calls and expected single authorized title GET were observed. The previously captured chat state lacked the expected answer. The same unchanged target failed at the same line on exact B (iteration 18 of 30) and on this candidate (iteration 7 of 30), 29/30 passes on each. Source, timeouts, authority and assertions are unchanged. The test can capture an idle projection before waiting for the title callback: its title branch checks `!streaming` without requiring an accepted message. A separate observer copy (not included in the paired methods) passed 12/12 per side initially. In a further 80 runs per side it caught two instances on B and one on the candidate, each with the same chat going from zero accepted messages and zero rows to one accepted message and four rows, answer present, after the title callback. It passed in the second integrated run. No claim that every possible UI timing issue is ruled out.

**Unchanged integrated replay.** `ChatViewModelTest.stopDuringReasoningPersistsAnInterruptedAssistantWithThePlan` failed after passing in the first run. Despite the name this uses an Anthropic stub, not ChatGPT Plan. At line 3288 the last saved row immediately after Stop was User instead of Assistant. An unchanged 30-run check on each side passed **30/30 on B, 29/30 on the candidate**. Candidate iteration 3 reproduced exactly the same assertion. Treat this as an unresolved candidate-only observation and a release blocker, not a known baseline failure. In both revisions, Stop publishes a non-streaming state before cancellation completes, while the test reads SQLite after observing that state. A race with the final save is plausible, not established by the assertion alone. Neither a new regression nor a harmless fixture failure is assumed.

The second run also failed `HomeStarterBindingTest.aStarterCardInAnEmptyBoundFolderStartsWithoutOpeningThePicker` (OpenAi stub), which passed first. Robolectric reported `CalledFromWrongThreadException` and Compose `SlotTable` raised `ArrayIndexOutOfBoundsException` in the **same** test. The unchanged two-test class passed 2/2 in isolation on B and 2/2 on the candidate. The integrated failure remains unexplained. No third integrated run or changes to source, waits or assertions.

The [ledger](scripts/plan_cache_jit/ledger.json) includes fixture SHA-256s, exact paired method outcomes and sorted-name digests. These groups overlap: do not sum them or equate a red test with a distinct production defect. Only the two new files overlay B. An older Plan regression test was separately strengthened to reject item-only success, not counted as a paired red.

### What Send actually did on the host

The fixtures use real request serialization, a fake account token and a test-only interceptor redirecting to 127.0.0.1 after serialization. It strips authorization. No production test endpoint, external inference or real account session. The independent verifier reconstructed the tested trees from public B plus the patch.

| Replayed scenario | B → candidate |
| --- | --- |
| Send a first greeting in a title-eligible chat | **2 → 1 POST**. The removed POST was its title, not its answer. |
| Manually titled, two ordinary messages on GPT-6.3 Astra Low | **2 → 2 POSTs**. First request **15,269 → 15,285 bytes**, same 681 bytes of guidance and same 14,029 bytes of tools (41 built-ins). This is not request compression. |
| Read a project fixture and follow up | One complete call/output pair. Successive input item counts **5/7/9 → 6/8/10**, the extra item being the relocated guidance. Same 54 built-ins, including pre-existing worker tools with no worker model selected; no worker was run. |
| Unrelated rejection after reasoning plus numbered cap rejection | Three human turns across two fixtures, **5 → 3 POSTs**. Both removed retries had identical bodies to the just-rejected send. |
| Server received body then disconnected before status; or disconnect mid-answer | **2 → 1** in each. HTTP 503 followed by success still used two physical attempts, one automatic retry. |
| Empty completed response, with or without usage | **2 → 1** in each. Visible failure, no automatic second send. |
| Inert file-read item done, no completed response | B ran the fixture read and sent a follow-up. Candidate stopped before running it. |

Stop after an observed POST retained an unknown terminal, and first rejection appeared in the same view-model state used by Settings. Three mixed responses (field missing, no usage, explicit zero) gave cache-read coverage **1/3**, not a 33% hit rate. Manual Retry reused one human tail. Reopening a custom-prompt chat after a time-zone change retained the old observation and appended the new one. Ordinary and project fixtures kept old input and tool JSON on unchanged paths. The non-Plan API-key and compatible wire controls, blank input, proxy/lookalike routing and 4K local composition were unchanged in the independent fixtures. Local JNI was not run. The first integrated host run passed all 151 ChatViewModel tests, including switching chats during a live turn, selecting a smaller model, returning to a saved model and reopening after Undo. These are host scenarios, not physical taps.

### Replay and open gates

JDK 21, Gradle 8.13, Android SDK 35, offline cached dependencies and Robolectric artifacts. The host used one worker and one test JVM (480 MiB heap), `robolectric.offline=true`, `robolectric.dependency.dir` pointing at cached artifacts, and IPv4 loopback. With matching settings in an absolute `RIVET_INIT_SCRIPT`, use a clean checkout of this branch. The following prepares a separate B checkout with only the two new test files. B **must exit 1 with exactly the ledger assertions**, not a build failure. Run commands individually.

```bash
base=5f42341cc59b08c83f7bde0392228410ae2d40ea
tmp=$(mktemp -d)
git worktree add --detach "$tmp/parent" "$base"
tests=app/src/test/java/com/kaiser/rivet
for name in chat/PlanCacheJiTTest.kt provider/PlanReceiptJiTTest.kt; do
  cp "$tests/$name" "$tmp/parent/$tests/$name"
done
git -C "$tmp/parent" diff --exit-code "$base" -- app/src/main
args=(--offline --no-daemon --max-workers 1 -I "$RIVET_INIT_SCRIPT"
      '-Dorg.gradle.jvmargs=-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4'
      -Pkotlin.compiler.execution.strategy=in-process)
pair=(:app:testDebugUnitTest --tests '*.PlanCacheJiTTest' --tests '*.PlanReceiptJiTTest')
(cd "$tmp/parent" && gradle "${args[@]}" "${pair[@]}")
gradle "${args[@]}" "${pair[@]}"
gradle "${args[@]}" :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest --continue
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

**Still pending:** actual handset Stop, switch chat, switch model, Retry and reopen; real signed-in model slug; cold/warm provider counts and user-visible output parity under the same route, model, effort and task. A supported sign-in and an approved later test window are needed. The current window was not used. If provider fields are absent, keep the result unknown. No account charge, savings, percentage of plan, cache-hit rate or incident cause is inferred from bytes or simulated usage.

<details>
<summary>Historical Batch B report at 5f42341c, including its earlier Batch A history</summary>

# Rivet 3.0 Batch B · Local packs and on-demand skills

**For hb review, not release. One unresolved full-run timeout. Live credentials are OFF.** Settings has a clearly marked offline demo. It never accepts a key, reads an existing credential or makes a credential request. No APK, version change, merge or release.

## Review target

- Branch: `fix/rivet-3-batch-b-runtime`. Exact accepted A parent: [3312bd51189efd2b1a7b2ce6b139c76661db26f9](https://github.com/Kaiser0733/rivet/commit/3312bd51189efd2b1a7b2ce6b139c76661db26f9), tree `46b1c54bab34209b432c6f613b53152c52e727b6`.
- The first seven commits replay the [prior offline B work](https://github.com/Kaiser0733/rivet/tree/fb45076befe96544e0aa191c2d2c9aeabe4937ef) with original commit references. Its eighth, report-only commit did not replace A's evidence. The old branch is unchanged.
- Tested **local** implementation `9664637229729562b2c19190cf8c01c5cf15fadd`, tree `f15206611ed59a337ae789cafcf1a02ac8038a4f`. Main sources `6efa052a573d5f571f556d1df0e922a9d255e9d8`; test sources `7dc84e268eddf1dd54e832444353415015f2de25`. Later commits add only the guide, independent replay materials and this report. Published commit IDs may differ; tree IDs identify the tested bytes.
- The seven prior offline groundwork commits came from GPT-6.2 Astra subagents. GPT-6.3 Astra Max subagents handled both runtime integration and independent verification, coordinated by Maki. No terminal, cache hotfix, provider transport, database schema, updater, build or signing change. The old A report appears below as history, not a verdict on B.

## What changed and where to check

| Slice | Entry point | Boundary |
| --- | --- | --- |
| Local packs | [Format and tap guide](docs/rivetpack-v1.md), [sample](app/src/main/resources/rivet-packs/project-overview.rivetpack.json), `PluginSettings`, `PluginPackStore` | Local-only document import. Strict JSON, ≤512 KiB. Review and replacement do not run a tool. Installation and replacement start disabled. Limit 16 installed, four enabled per project, one chosen per task. |
| Project read | `PluginRegistry`, `ChatViewModel`, `AgentToolExecutor` | Try and the selected `plugin_read` share one native read implementation. Only fixed root-name and build-marker projections, ≤32 entries per step, ≤2 KiB output. No manifest contents. Ordinary sessions and workers receive no pack schema. Unsupported local routes can use native Try. |
| Skills | `SkillDiscovery`, `SkillSettings`, `SkillPreferenceStore`, `TaskResources` | Legacy name priority stays intact. The manual asset is unchanged. `/review-diff` and `/diagnose-test-failure` are manual-only; a picker choice is checked again at Send. Qualified pack guides can read declared references only. No full catalogue on a new request or miss, no LLM picker. |
| Revocation and restart | `ActionDataEpochStore`, `WorkerRoutes`, `WorkerRunner` | B narrows A's existing scope and final dispatch checks. It binds the actual source, version, digest, preference or pack activation, project grant and model route. A changed assignment cannot silently load another file on resume. A protected chat that no longer matches stays visible but requires a new chat for further use. Already transmitted data cannot be withdrawn. |

The new guides fit a byte ceiling, not a measured tokenizer gate. Oversized selected bodies are refused. Rivet refuses to queue a skill while a turn runs. Select it again after that turn. Pack updates or enabling again do not restore old selections. Selected reads can cost an ordinary tool follow-up. The [host receipt](scripts/batch_b_jit/host.json) pins the bundled sample (format 1, version 1.0.0, both operations v1) and three [indexed guides](app/src/main/resources/rivet-skills/built-in-index.json), each version 1.0.0, by size and SHA-256.

## Measured on December 12, 2026

| Run | Result | Interpretation |
| --- | --- | --- |
| Full application JVM, Robolectric and Compose | First: 2,603/2,604. Replay: 2,604/2,604. | Unchanged code and test selection. 10m 36s then 5m 35s; each has 435 XML files, no errors or skips. |
| Terminal JVM | 2/2 passed (forced fresh, 22s) | Unchanged module. |
| Python | 126 passed, 3 skipped of 129 | CPython 3.12.16 lacked the shared Unicode and TLS extensions for three checks. No failures. |
| [Matched A/B replay](scripts/batch_b_jit/README.md) | 22 assertion reds → green; 40 green controls | Identical fixture bytes per side. These are method outcomes, not a count of distinct defects. Do not add them to the full suite. |

The [host receipt](scripts/batch_b_jit/host.json) records the full-run counts and sorted test-name digests. The separate [matched ledger](scripts/batch_b_jit/ledger.json) covers 62 methods per side (48 in the app suite, 14 additional). The two Settings tests hitting the missing Plugins row are overlapping capability witnesses, not two defects. Unchanged worker body-once behavior is a control. Candidate-only APIs and negative checks are not claimed as parent failures.

**Unresolved first-run timeout.** `ChatViewModelTest.theUndoRowComesBackAfterARestartFromTheSavedCheckpoint` timed out at `undoFixture` line 3734 waiting 15 seconds for the selected project to load. It had not reached the write, Undo or restart. The fixture, wait and assertion are unchanged. The class rerun passed 151/151. The target completed in 279 ms in that rerun. The initial standalone A JVM stayed open after its listener reported 20/20 and was stopped. With a runner that exits explicitly after JUnit reports, both A and B finished cleanly at 20/20 each. The test and timeout were unchanged. No production or timeout change was made for this result. A green repetition does not explain the original timeout.

**Stop investigation.** The first local candidate (6e510b1) had 2,597/2,597 passing. The hardened provisional candidate (9c15212) had 2,601/2,602 passing. The unmodified two-worker Stop test timed out once in 60 targeted repetitions on A and once in 60 on that candidate. A [controlled interleaving](app/src/test/java/com/kaiser/rivet/subagent/WorkerStopBoundaryJiTTest.kt) exposed a real status bug on both: while the second admission held the queue lock, Stop closed the first worker's gate before cancellation arrived. No model call escaped, but its status was Failed (workspacechanged) rather than Stopped. B now recognizes that specific owner denial before any model response or tool call. Actual workspace revocation still fails, the second worker completes and the stopped worker's saved and visible state agree. On the corrected candidate the unchanged Stop target passed 60/60 repetitions and its full class passed 10/10. The original 3-second test is unchanged. Timeouts are not counted as matched assertion failures.

**Entry-point checks.** On host fixtures: Settings → import/review/cancel or install disabled; enable the sample for one bound project; Try twice with changed directory contents; disable, exit and reopen. Directory projections changed, with zero file opens or model calls on Try. In the composer, pick a pack, send, Stop before its read, then select Review a diff without carrying the pack. Changing the model, replacing a picked file or disabling then re-enabling requires a fresh choice. Switching chats does not transfer a running read. Revoking a pack after a read keeps the old answer visible after reopen but blocks the next protected send. Ordinary project setup may still query directory metadata; no later plugin read or provider dispatch was observed in the revoked case. Settings → Credentials → Review mock check → Not now shows “Not sent”; repeating with Use once shows only a demo result. Pausing or reopening discards the pending mock approval.

**Ordinary requests.** Loopback OpenAI-compatible HTTP with a real request serializer and synthetic SSE responses. The clock string alone is normalized. A carried a catalogue at message index 2 on each of the first two requests. Removing that one message and its comma from A gives exactly B's SHA-256 on both. The attachment body is unchanged. Measured B absent, installed-disabled and enabled-but-unused had identical normalized hashes, tool counts and three requests per run.

| Request | A normalized bytes | B normalized bytes | Tools on both |
| --- | ---: | ---: | ---: |
| Read `note.txt` | 22,342 | 21,803 | 54 |
| Read follow-up | 22,723 | 22,184 | 54 |
| Chat-only attachment | 1,183 | 1,183 | 1 |

That 539-byte subtraction can change the first applicable cache prefix after upgrade. Previously sent turns are not edited to remove old snapshots. The [component checks](scripts/batch_b_jit/components.json) kept retry bodies identical after clock normalization and appended after reopen without duplicating guides. Worker message text on both initial and resumed requests dropped from 1,031 to 614 bytes without a guide and 1,564 to 1,119 with one. Selecting Review a diff added 755 normalized request-component bytes over B's greeting and no selector call on all four synthetic routes (GPT-6.2/6.3 Astra, DeepSeek V4.1 Flash 1017 and local Llama 3.2 1B labels). A separate selected-pack loopback added 199 bytes to the initial request (198-byte schema plus comma). Removing just that entry recovered the unarmed request's normalized hash. The typed result was 103 bytes. That task used two requests rather than the unarmed control's one. The next ordinary turn had no pack schema. These are byte checks, not paid usage, provider cache hits or quality evidence.

## Reproduce and limits

JDK 21, Gradle 8.13, Android SDK 35, dependencies and Robolectric images cached. The host used one Gradle worker, one test JVM (480 MiB), local Robolectric artifacts, IPv4 loopback and temporary module output directories. From a prepared checkout, point `RIVET_INIT_SCRIPT` at a local Gradle init script setting `maxParallelForks = 1`, `maxHeapSize = '480m'` on `Test` tasks, and test system properties `robolectric.offline=true`, `robolectric.dependency.dir` set to the cached artifacts directory and `java.net.preferIPv4Stack=true`:

```sh
./gradlew --offline --no-daemon --max-workers 1 --continue -I "$RIVET_INIT_SCRIPT" \
  -Dorg.gradle.jvmargs='-Xmx1360m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=4' \
  -Pkotlin.compiler.execution.strategy=in-process \
  :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

These runs did not test a parallel Gradle worker matrix. The direct matched replay used compiled Gradle classpaths plus Kotlin/JUnitCore; the supplied Gradle replay helper was input-checked, not counted as another full replay. A provisional retry fixture read the previous error before cleanup; its final version waits for the old run to leave the active set and keeps the assertions. No physical install-over, OEM document provider, low-RAM PSS/latency, OS process-kill matrix, real tokenizer, device model, provider bill or live cache hit was measured. Host reopen recreates owners and storage; it is not phone process-death proof. The built-in shell shares the app identity, so there is no demonstrated OS vault boundary. No live card enrollment, device key authentication, TLS adapter or credential egress/isolation collector is claimed. Before freezing the format, confirm that one local data-only file is enough. Before any live card work, choose the exact recipient and operation and prove isolation separately.

<details>
<summary>Historical Batch A report at 3312bd51 (unchanged text)</summary>

# Rivet 3.0 Batch A: PR #57 verification

**Review status: hold.** hb did not establish a new production defect in [PR #57](https://github.com/Kaiser0733/rivet/pull/57). This round corrects the tests and their evidence. The next step is independent re-audit, not deployment. Offline tests can verify specific app behavior. They cannot qualify a release or prove cost, cache hits, model quality or a safe install-over on a phone.

## Sources and scope

- Branch: `fix/rivet-3-batch-a`, for independent review under PR #57.
- Original parent: [f3369018](https://github.com/Kaiser0733/rivet/commit/f33690189d7c19269a84de97689f42f70e6f8ec0).
- First audited PR head: [b234ff4f](https://github.com/Kaiser0733/rivet/commit/b234ff4fba4c3bff8099e705509aa7b82b22e93d). Its immediate predecessor [2339f508](https://github.com/Kaiser0733/rivet/commit/2339f5089b1358b0e91625a980b13d9d564cabd1) has the same production and tests; the difference is the original report only. The old environment-pack report is still available [in the parent](https://github.com/Kaiser0733/rivet/blob/f33690189d7c19269a84de97689f42f70e6f8ec0/report.md).
- Audit changes: [strict offline budgets](https://github.com/Kaiser0733/rivet/commit/14cf872ebf7a9f6f6845e99186f802761ed5065b), [portable storage fixture](https://github.com/Kaiser0733/rivet/commit/c8b1d23b03b5d9d7d5f108ecb6b6d35fe8b1e1b9), [raw byte pins](https://github.com/Kaiser0733/rivet/commit/6a0e9bbbe6f07360e352f79c33f9697ed212934b). The integrated full-suite source is the last of those (tree `3bb8c7b826f12cfcc68b08b368222013dc8ff4ae`). Production `app/src/main` stays at tree `bba90210756b61a5cca7546dfaff367227bf6719` from the first PR head.
- Batch A moves approval and late dispatch checks into the app, records uncertain effects across resumes, and binds private data and worker requests to the allowed scope and route. The native settings distinguish Defaults, Blank and Custom. Blank removes optional guidance, not the app's minimum safety instructions or permissions.
- The audit fixtures and evidence (December 11, 2026) were prepared by GPT-6.2 Astra (Max), with Maki coordinating. No merge, release, APK, production signing, updater or version change in this round.

## Why the earlier headline was withdrawn

| Run on b234ff4f | App run | What the evidence says |
| --- | --- | --- |
| [GitHub Actions 48814123506](https://github.com/Kaiser0733/rivet/actions/runs/48814123506) | 2,466 passed; 0 failed, errored or skipped | 406 app JUnit XML files in the original CI artifact. One runner passed. |
| hb's independent run | 2,441 passed; 25 failed out of 2,466 | hb reported 21 Termux/SAF fixture failures, two Sandbox dispatch timeouts, one Terminal dispatch setup failure and one full-suite chat failure which passed in isolation. hb also saw 127 Python passes and two skips out of 129. |

These are distinct observations. CI did not reproduce hb's runner. The Termux tests exist on the parent; the Sandbox and Terminal dispatch classes were introduced on this branch, so testing those on the parent requires an overlay. hb reported ten genuine parent-red/fix-green witnesses, 15 changed test files that could not compile on the parent as written, and three tests failing in setup on both sides. The old totals of 25 defects and 24 controls are withdrawn, not treated as a starting balance. The [original CI ZIP, artifact 16538551754](https://github.com/Kaiser0733/rivet/actions/runs/48814123506/artifacts/16538551754) had SHA-256 `20ed5edf6a580cfe1eff5e4a9f1f5fd3e1f65e80e3df5bb474cecc66f28b7487`.

## Matched evidence

The ledger below counts each named behavior once. A compile error, setup failure, timeout, same-side failure, incidental exception or candidate-only API is not a parent witness. A candidate-only pass can still be useful regression coverage. See the checked-in matrix for the exact sources, assertions and controls; these tests are not added to the full suite totals.

The [replay guide](https://github.com/Kaiser0733/rivet/blob/b02f09de19e2c3d4cf19fcb8f78c7fb4c4b034ab/scripts/batch_a_jit/README.md), [case list](https://github.com/Kaiser0733/rivet/blob/b02f09de19e2c3d4cf19fcb8f78c7fb4c4b034ab/scripts/batch_a_jit/cases.tsv), [source selections](https://github.com/Kaiser0733/rivet/blob/b02f09de19e2c3d4cf19fcb8f78c7fb4c4b034ab/scripts/batch_a_jit/sources.tsv) and [per-method receipt](https://github.com/Kaiser0733/rivet/blob/b02f09de19e2c3d4cf19fcb8f78c7fb4c4b034ab/scripts/batch_a_jit/results.json) are checked in together. The runner compiled the same 18 selected test/helper sources on the original parent and on the exact audit source. A red counts only when the parent reaches its predeclared behavioral assertion and expected test frame, and the candidate passes. It does not count hb's overlapping ten a second time.

| Same 29 named methods | Passed | Expected behavioral failures | Other failures, errors or skips | Gradle exit |
| --- | ---: | ---: | ---: | ---: |
| Parent f3369018 | 5 | 24 | 0 | 1 (expected), 3m18s |
| Audit source 6a0e9bbb | 29 | 0 | 0 | 0, 3m45s |

**24 parent-red → candidate-green witnesses; 5 controls green on both.** There were no unexpected or missing methods. The receipt identifies both public commits and their exact trees; its SHA-256 is `fa8f8d1b4fdb5cf3c557cf4db9b887f9e067a889f9436add129941261161b61c`. J05 (private worker recovery) has three candidate-only intact/missing/malformed journal checks, not a 25th matched witness. J04 proves the parent's first missing-refusal assertion, not a later launch count the assertion prevented it from reaching. See the case guide for the other boundaries.

Replay from a clone containing the three source objects. Choose an output directory that does not yet exist:

```sh
python3 scripts/batch_a_jit/check_verdicts.py
python3 scripts/batch_a_jit/run.py --candidate 6a0e9bbbe6f07360e352f79c33f9697ed212934b \
  --out "$PWD/batch-a-jit-evidence"
```

For a disconnected host, supply `--gradle` with the path to an offline Gradle wrapper as described in the guide. The helper verifies the expected *nonzero* parent process and the complete two-sided JSON result; running a single filtered test on the parent is not a substitute.

## Full suites and host differences

| Source and environment | Suite | Run | Passed | Failed/errored | Skipped |
| --- | --- | ---: | ---: | ---: | ---: |
| Exact 2.2.0 parent, regular Linux temp directory | App JVM/Robolectric/Compose | 2,425 | 2,425 | 0 | 0 |
| Same parent and environment | Terminal JVM | 2 | 2 | 0 | 0 |
| Audit source 6a0e9bbb (deeper linked Linux temp directory) | App JVM/Robolectric/Compose | 2,468 | 2,468 | 0 | 0 |
| Same audit source and linked temp directory | Terminal JVM | 2 | 2 | 0 | 0 |
| Parent, original PR head and audit candidate; CPython 3.12.16, static modules (each run) | Python | 129 | 126 | 0 | 3 |
| Same three revisions; CPython 3.12.10 with shared modules (each run) | Python | 129 | 129 | 0 | 0 |

The clean parent command exited 0 in 8m06s (392 app XMLs). On the audit source, the first Gradle daemon disappeared before it wrote complete app XML. A malformed retry exited before tests. Neither supplies an app count. The unchanged, unfiltered retry on the deeper linked path completed in 5m05s with one Gradle worker and a 640 MiB daemon heap. The 406 app XMLs contain 2,468 distinct cases, no duplicates. All 151 chat ViewModel cases passed in this full run as well. The terminal's two cases ran on that same linked source during the first invocation; the successful retry reused their up-to-date XML. The two extra app methods versus the original PR are the linked-volume regression and the raw-wire check.

The three skips were the Unicode/IDNA shared-extension case, the case requiring both Unicode and TLS shared objects, and the child-process TLS case. None are counted as passes. The separate shared-module interpreter provided both `_ssl` and `unicodedata` as loadable libraries. These host dependency results do not override the two skips hb reported.

The local pre-fix comparison was focused, not another full-suite claim. The product, fake document provider and three selected test classes matched the original PR tree; an unrelated coordinator-budget test differed and was not selected. On these inputs, a physical JVM temporary directory gave **47/47 passes**. With the same code and a symbolic link to a deeper physical path, **23/47 passed**: 21 of 42 Termux checks, both Sandbox checks and one of three Terminal checks failed; none skipped. The original 2.2.0 parent’s own Termux class also went from 42/42 on a physical path to 21/42 under the link. These are controlled reproductions of the class/count fingerprint; hb’s machine and the cause of its separate chat flake are not established by this experiment.

The fake document provider built a document ID using a logical volume path and a canonical child path; under that link, its relative path could point to the wrong file. The fix canonicalizes both in the fixture. One test also expected the logical path from a shell that intentionally runs `cd -P`; it now checks the physical path. A new test proves the storage grant can read and write the same document through the link. No app permission, alias lock, file-content, launch-count or time limit was relaxed.

Original `ChatViewModelTest` on the linked path: all 151 methods passed when the class ran by itself. The identity and cause of hb's full-run flake remain unknown. Separately, `primaryDocumentsRoundTripWhenTheHostTempDirectoryIsASymlink` failed with `WorkspaceFailure` against the old fake provider and passed with the fixed provider on identical product code. That is a test-fixture regression witness, not another product fix.

On a symlink-capable Linux reviewer machine, repeat the path comparison on the original PR head or on this fix:

```sh
base=$(mktemp -d)
mkdir -p "$base/physical/nested/tmp"
ln -s "$base/physical/nested/tmp" "$base/logical"
cat > "$base/path.init.gradle" <<'GRADLE'
allprojects { tasks.withType(Test).configureEach {
    systemProperty 'java.io.tmpdir', System.getenv('RIVET_AUDIT_TMP')
} }
GRADLE
for dir in "$base/physical/nested/tmp" "$base/logical"; do
  status=0
  RIVET_AUDIT_TMP="$dir" ./gradlew --offline --no-daemon --rerun-tasks \
    -I "$base/path.init.gradle" :app:testDebugUnitTest \
    --tests '*TermuxSharedProjectTest' --tests '*SandboxDispatchJiTTest' --tests '*TerminalDispatchJiTTest' || status=$?
  out="$base/$(basename "$dir")-xml"
  mkdir -p "$out"
  cp app/build/test-results/testDebugUnitTest/TEST-*.xml "$out/"
  printf '%s: Gradle exit %s; XML in %s\n' "$dir" "$status" "$out"
done
```

On the tracked 2.2.0 parent, select only `TermuxSharedProjectTest`; the other two classes do not exist there.

## What the offline prompt tests measure

**Empty workspace.** These two fixtures offer the same 53 tools, select Defaults, supply no messages or images, and set a nominal 16,000-token window. Both use the guided OpenAI-compatible profile. The second model ID is a fixture string, not the live River deployment. Bytes below are UTF-8 component lengths, before HTTP serialization. The tool column sums names, descriptions and parameter JSON. Rivet's estimate adds two bytes for empty history, a *modeled* 5,216 bytes of framing and the model ID; it divides the total by three, rounding up. The 45% is the UI meter's rounded estimate. None of these are provider tokens.

| Fixture model ID | Model B | System B: parent → audit | Tool components B: parent → audit | Estimated input: parent → audit | Meter |
| --- | ---: | ---: | ---: | ---: | ---: |
| `test-model` | 10 | 3,234 → 660 | 15,154 → 15,840 | 7,872 → 7,243 | 49% → 45% |
| `deepseek-ai/DeepSeek-V4.1-Flash` | 31 | 3,255 → 660 | 15,154 → 15,840 | 7,886 → 7,250 | 49% → 45% |

The measured tool components grew by 686 bytes while the system text shrank. `CoordinatorBudgetTest` pins the current sizes, estimate and percentage with equality. A request that changes in either direction calls for inspection; slipping under the old ceiling no longer passes as a reproduced baseline.

**Actual serialized bodies, no model.** `CoordinatorBudgetTest.loopbackChatBodiesPreserveEarlierBytesWhenTwoMessagesAreAppended` composes the guided default for an OpenAI-compatible adapter and sends it to a local HTTP fixture. The first message is `Read café.`; the second request adds the fixture's `ok` reply and `Quote its name.`. Each run must make exactly two requests and retain the first body byte-for-byte outside that one insertion. In this JSON layout the tools are *after* the closing message-array bracket: they remain identical as a suffix, not part of the shared contiguous prefix.

| Same fixture on each tree | First JSON body | Second JSON body | First differing byte between requests (zero-based) |
| --- | ---: | ---: | ---: |
| 2.2.0 parent | 22,468 B | 22,548 B | 3,380 |
| Audit candidate | 20,554 B | 20,634 B | 780 |

Both add 80 bytes. Both candidate bodies are 1,914 bytes smaller; the unchanged raw prefix is 2,600 bytes *shorter*, not longer. Neither raw HTTP ordering nor this byte offset tells us how a provider arranges or caches its input. The full candidate test pins both body sizes and the offset. For the historical measurement the same capture and all-byte append assertion ran against the parent app, using its original `ChatViewModel.systemInstruction(workspace = true, model = config.model, phoneAccess = true, tools = tools)` and unmodified `tools` to build the request in place of `PromptComposition.build`. Its three historical wire-size expectations are the parent row above. The parent’s own three budget tests passed. Its source-adapted wire control passed once; all four budget and wire tests passed on the audit candidate. This is a matched size/control measurement, not a parent-red product witness or an addition to the full totals.

**Logical bytes are a third measure.** In the original CI `reports/prefix-efficiency.json`, `PrefixEfficiencyTest` compares two projections inside the same codebase, not two PR commits. Its “baseline” emulates the older code-20 rewrite. In the inspect fixture the first logical frame grows from 12,357 to 12,548 bytes (+191); later requests still append 221 and 219 bytes without changing earlier logical bytes. Nested instructions and the second turn each remove one accidental prefix rewrite, while compaction deliberately breaks the prefix. Summing logical request lengths within each fixture, all five grew: inspect +573 B, edit +764 B, nested +937 B, two turns +1,337 B, compaction +2,221 B. These are newline-delimited logical frames, not HTTP bodies, cached-read counts, a tokenizer or a cost estimate.

**Not measured, on any tier:** actual deployment token counts; provider-reported cache reads, writes or retention; total tokens or billed cost per verified completion including failed attempts and retries; or quality and latency on real tasks. The local budget tests use Rivet’s estimator; the local exact-prompt guard uses a test backend with scripted token counts. Neither measures the exact Llama template/tokenizer, model behavior or peak handset memory. The model IDs in offline tests do not certify a provider, checkpoint or account. The gates for GPT-6.2 Astra at Max reasoning, River DeepSeek V4.1 Flash 1017 and on-device Llama 3.2 1B stay open. No hosted provider was contacted. The loopback tests use a dummy credential; no key or model spend was needed. Smaller fixtures do not prove that ordinary tasks use no more tokens.

## Reviewer commands and remaining limits

From the tested revision with Gradle 8.13, JDK 21, Android SDK 35, NDK 27.2.12479018 and the JVM/Robolectric dependencies cached:

```sh
# With the linked-temp setup above; omit -I and RIVET_AUDIT_TMP for the regular parent run.
RIVET_AUDIT_TMP="$base/logical" ./gradlew --offline --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx640m -XX:MaxMetaspaceSize=384m -Dfile.encoding=UTF-8' \
  -Pkotlin.compiler.execution.strategy=in-process -I "$base/path.init.gradle" --continue \
  :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
./gradlew --offline :app:testDebugUnitTest --tests 'com.kaiser.rivet.chat.CoordinatorBudgetTest'
```

On fully offline hosts, pass Robolectric’s test JVM properties `robolectric.offline=true` and `robolectric.dependency.dir` pointing to the installed instrumented Android jars. Allow loopback sockets for test servers.

Read `app/build/test-results/testDebugUnitTest/TEST-*.xml` and the terminal module's matching directory for counts and per-method outcomes. Measure a run before rerunning with a filter; Gradle replaces XML for that task. Missing Python shared extensions yield skips, not passes. An Android JVM test, a loopback server or a mock platform receipt is not a handset or a real model.

**Still on hold:** a same-signer, no-wipe install-over of the owner's existing build; real SAF/Termux grants, OS/OEM handoff and process-death behavior; long-session and low-RAM performance; and the per-route quality and cost checks above. An owner phone walkthrough must be install/tap only. No USB, ADB, shell commands or model download should be required.

# Batch A · One repair round on PR #57

**Scope:** `fix/rivet-3-batch-a` only, from [d4509a6879e78efaa9adc9a35dba10bfdcfb387a](https://github.com/Kaiser0733/rivet/tree/d4509a6879e78efaa9adc9a35dba10bfdcfb387a). Everything above this point is historical. This round compares the repair to that exact base. No Batch B product code, version bump, updater change, signing, packaging, release or merge.

## What to expect in the app

| Flow | Working path | When a check fails |
| --- | --- | --- |
| Switch chats while a local model is starting | Send in B with A still busy. B keeps its history and accepted message during provider lookup, while queued, after reattaching and through completion. A finishes in A. | B shows its own lookup failure. Stop while waiting cancels that turn and clears the slot so a fresh send can run. |
| Move a chat to a new project | A short conversation needs no extra summary. After a new project-bound message, manual `/compact`, automatic trimming and overflow recovery can use the current project's segment. The mixed transcript and archive remain in the app. | No current bound turn, unverified scope or changed recipient: do not submit the old material. No replay of the old project's summary or untagged rows on reopen. A fallback must be smaller and below the hard limit to be tried. |
| Save memory | Review the exact normalized facts once before saving, including in Basic YOLO and YOLO. The same native review applies to direct and batched saves. | Denial, stale approval or loss of the project grant prevents the write. |
| Coordinator and workers | An unchanged recipient and allowed model can continue. Effort alone does not change the recipient. Worker assignments remember the route and prompt revision. Stop and Pause work even before first dispatch. | Reject a changed connection or withdrawn worker choice. A legacy worker missing an assignment receipt needs a new assignment. Retry needs the interrupted request's own route, including a goal round. An observation cannot supply one. |
| Browser controls | An unchanged control can still run. A reviewed control is bound to the tab, document revision and target. | A reload, changed target or user takeover retires the old review. Refusal before activation means not sent. A lost reply after activation stays unknown: no automatic repeat, including on recovery. Safe inspection remains available. Opaque frames, canvases and touch-only controls may need manual takeover. |

The switch and move checks drive the chat coordinator with held callbacks, local storage and fake providers. Manual compaction checks both the live route and the current project segment. A separate temporary check used a synthetic registered value: the old checkpoint request included it, the repair masked it. Four additional memory checks exercised allow with a stale follow-up, deny, Stop and lost folder access. Those diagnostics are outside the matched counts. Browser checks use callback stubs and recorded state, not a live page. A callback confirms local activation, not that the site accepted a submission. Page-world JavaScript is not isolated from page code.

## Evidence against the actual parent

The [method ledger](docs/batch-a-repair.tsv) names each matched test, required parent assertion and source frame. Parent Gradle ran with **only nine new test files** over untouched d4509a6 production. The 55 distinct methods yielded **44 expected assertion failures, 11 passing controls** (exit 1, no errors or skips). The repair passed **55/55** with the same test bytes and method IDs in the full Gradle XML. A separate Kotlin 2.1.10 overlay on the compiled parent also passed 55/55 under JUnit. It is a cross-check, not an additional 55.

| Test group | Parent red | Parent green | Repair pass / run |
| --- | ---: | ---: | ---: |
| Held local lookup, queue and selection | 5 | 0 | 5/5 |
| Moved history and compaction | 5 | 2 | 7/7 |
| Browser review and uncertain replies | 14 | 2 | 16/16 |
| Memory, coordinator and worker route | 15 | 6 | 21/21 |
| Early Stop or Pause, and Retry of goal rounds | 5 | 1 | 6/6 |
| **Total** | **44** | **11** | **55/55** |

The `ChatViewModelTest.conversationSwitchKeepsTheOriginalTurnLiveAndDurable` CI assertion at old line 4011 is a **separate test synchronization correction**, not a production red. Previously the first chat finishing was taken as proof the second had committed. It now waits for both and checks both durable replies, using the same five-second limit per event with no polling or sleeps. With the revised wait, the single method passed 50/50 on unchanged d4509a6 code and 50/50 on the isolated switch fix. The five held-lookup tests above demonstrate the separate visible-state defect. They passed ten repetitions each in the switch lane. Repetitions are not added to suite totals.

The 48- and 49-case drafts were superseded, not added. The final set fixes the fake provider's prompt selection, covers pre-scope history and includes the six handoff and Retry cases. Two existing worker fixtures now provide the actual coordinator or a valid prior assignment. Their original behavioral assertions remain in place.

Provisional worker checks caught a lost shell-specific refusal message and two lifecycle races. Cleanup is now registered before exposing the task and finishes before restore. A denied shell tool still gives its specific refusal without preparing or running it. The revised worker checks also keep a native goal round's route separate from a previous human request.

Full test-file SHA-256, relative to `app/src/test/java/com/kaiser/rivet/`:

```text
9b6d33c214629db5bd096c29945ba9d343e83b620a19139cb73ced78026724e6  chat/SlowLocalSwitchJiTTest.kt
4ed1665c769c182dc674a6548af226f504cea56f03c639ebf38531d6f4fd12bd  chat/MovedChatCompactionJiTTest.kt
dfc2199048fd9c81de81726aa8ad1c5ab5b7e4f383ecc1b42d60a74a13ffd2f5  agent/MemoryConsentJiTTest.kt
7f2f8ec7f9ce318cdcbbf1789046ed84bb4dc37e13eb063130fde993108ffdf2  subagent/WorkerRouteJiTTest.kt
73d8783fd00e1cf691bf011f2c91dc37f813af5276e36bd7f011a49bebf71462  chat/CoordinatorRouteJiTTest.kt
3230e523784d9396b77fe163121119e1a0ee15fee607d64871d12664feeb6ca3  browser/BrowserControlJiTTest.kt
cd30bf8adb28e6a357b87b3c186b178fa6cb2f11e3cf581f542b12d2856352dd  agent/BrowserDispatchJiTTest.kt
c3fe3a241b9706073e21d948e004875f853858bf2c370cb921b80364c0078def  subagent/WorkerHandoffJiTTest.kt
81a0a6171d38c4b5cae7ab02369a6ac2f90769f9b56db346062fd60d983ecdad  chat/RetryScopeJiTTest.kt
```

To replay, take clean separate checkouts of the base and repair. Copy exactly those nine test files from the repair onto the base at the same paths. Do not copy any production, fixture or synchronization change. From each checkout with the SDK and dependencies ready:

```sh
./gradlew --offline :app:testDebugUnitTest \
  --tests '*.SlowLocalSwitchJiTTest' --tests '*.MovedChatCompactionJiTTest' \
  --tests '*.BrowserDispatchJiTTest' --tests '*.BrowserControlJiTTest' \
  --tests '*.MemoryConsentJiTTest' --tests '*.CoordinatorRouteJiTTest' \
  --tests '*.WorkerRouteJiTTest' --tests '*.WorkerHandoffJiTTest' \
  --tests '*.RetryScopeJiTTest'
```

Keep the XML from each invocation separately. Each red must be the named assertion at the specified file and line. Compilation, fixture failure, timeout, wrong assertion, skip or a candidate-only API does not count. The older `scripts/batch_a_jit` matrix uses a different baseline. Of its 29 names, 28 passed in the regular app suite. J14 is a separate overlay, not a method in that suite. None are counted as new repair witnesses.

## Combined source and host suites

Git tree IDs of the tested code, independent of commit metadata:

- `app/src/main`: `625e316a6126de8c2131893c08dcc1420ba120da`
- `app/src/test`: `0ce384d09ce74414db426048947621c6cd2dfd4a`
- `scripts`: `284b184f45712198d81d80937a2c489355cd81b4`

Check with `git rev-parse HEAD:app/src/main HEAD:app/src/test HEAD:scripts`. The final documentation step changes only this report and its TSV ledger.

The unfiltered offline run passed **2,523/2,523 app** methods (415 XML files), including **151/151** in `ChatViewModelTest`, and **2/2 terminal** methods. No failures, errors, duplicates or skips. Gradle 8.13 on JDK 21 used one worker, an in-process Kotlin compile (2,700 MiB heap) and a fresh test invocation (800 MiB daemon). Both test tasks ran rather than reusing up-to-date results. Robolectric used an offline SDK cache. The test invocation finished in 5m21s after a 4m37s compile.

An earlier provisional full run lost its Gradle daemon before app XML was available. It contributes no app result. A first Python run passed 128/129: a source check explicitly required the old session-only goal filter. The updated check requires **both** the original session check and the new workspace check after a move, and rejects the old expression. Using CPython 3.12.10 with shared TLS and Unicode extensions, **129/129 passed on each side**, no skips. No new full Android parent run is implied by the focused parent replay.

```sh
./gradlew --offline --continue :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

## Ordinary wire and open gates

The [external test-only fixture](https://github.com/Kaiser0733/rivet/blob/fb45076befe96544e0aa191c2d2c9aeabe4937ef/app/src/test/java/com/kaiser/rivet/chat/BatchBWireControlTest.kt) (SHA-256 `1f7ca978d1c604a215a4e6fd0fd7458d1be8124e0283c1ff6b4b0c85caaedc9a`) runs the actual chat coordinator and HTTP serializer against a loopback stub. It adds no Batch B product code. Run that test alongside `CoordinatorBudgetTest`, `LocalPromptBudgetTest`, `PromptRegressionJiTTest`, `UserPromptWireJiTTest` and `ScopedPromptJiTTest` under `com.kaiser.rivet.chat`. The separate JUnit run passed 15/15 on each side, not additive to the suite above.

The project read, its tool follow-up and the next Chat only attachment together made exactly three HTTP requests per side. The first message array remained a prefix of the second and tools stayed unchanged. The file reference was present in the third request without the previous project's result. Body SHA-256 matched pairwise after normalizing **only the clock observation**. The byte counts below are before normalization.

| Body | Bytes on both | Tools | Matching normalized SHA-256 |
| --- | ---: | ---: | --- |
| Project read | 22,370 | 54 | `b6b05f123e15c7912da7b15298631391f9d24433f9bc9e0d12de52bf402d5f59` |
| Tool follow-up | 22,751 | 54 | `0f0546b93622bb53a5ad23460e9d47ebfee24c182ea621e5aecc8a3551bbbb9b` |
| Chat only attachment | 1,183 | 1 | `54cc5cde9afd7688c90b1f59845c1e184dca71ba49e7287f657191ab3606b511` |

In the separate empty 53-tool coordinator fixture, both sides measured 660 system bytes, 15,840 tool bytes and estimated inputs of 7,243 or 7,250 tokens depending on the model label. Its two loopback JSON bodies were 20,554 and 20,634 bytes on both sides, with the first differing byte at offset 780. The no-rise result applies only to the measured ordinary fixtures. Robolectric also printed SQLite CloseGuard warnings in both JUnit runs; passing request checks do not establish resource cleanup.

These are local checks, **not** provider tokenization, cache-hit or billed-cost measurements. No paid or live model comparisons, actual local inference, handset, install-over, real account or WebView trial, low-RAM/device QA, hosted CI result or release verdict is claimed. A green local run cannot establish those or prove the earlier CI timing issue never recurs. Batch B runtime, credential isolation, pack revision and result-publication checks remain separate gates.

</details>

</details>

</details>

</details>

</details>

# Engine intake and system-log lab

**HOLD.** This is a library reproduction path and a private test procedure. It is
not an app release, a sign-in test, proof of zero leakage or permission to use
someone's profile. The default project remains inert. Its optional API check only
accepts the pinned declarations and Kotlin compilation tasks. The separate
`qualified` project admits a candidate to isolated lab review, not distribution.

## Reproduce, without sharing binaries

Get the [successful job](https://github.com/Kaiser0733/rivet/actions/runs/49074855338)
[workflow at a7f6a271](https://github.com/Kaiser0733/rivet/blob/a7f6a271f14c864d832558aa9799472e7a872caf/.github/workflows/gv162-arm64-probe.yml)
as an unmodified local file (SHA-256
`855469a13638d2f502dd880a58a7cb219af1d7a0fa9fa7c9e350bfb35d6344a9`).
The 91,707,105-byte proof library, SHA-256
`32fb6839c777c1204691535f4a69c99a194bf79029fa38a31811c9ecf5acab45`,
existed only in that temporary runner. Neither the hash nor a stock AAR replaces it.

Use a clean, private, unprivileged x86-64 Linux builder with **no** keys, private
projects, publishing credentials, shared caches, uploads or untrusted Gradle init
scripts. Provision a dedicated volume (30 GiB free recommended), Ubuntu 24.04
tools including make, git, node, curl, unzip, zstd, tar and Python 3.12, JDK 25,
Android 37.2 revision 2, build tools 37.0.0 and platform tools. The standalone
recipe needs only the small engine QA source, patch and manifest. Keep any local
output outside all checkouts in a protected local directory. Commands below start
in `rivet-browser`. Use only in a reviewed private environment, not a public job.

```sh
python3 -I qa/engine_intake.py replay --workflow "$JOB" --temp "$WORK" --sdk "$SDK" --jdk "$JDK25"
python3 -I qa/engine_intake.py replay --workflow "$JOB" --temp "$WORK" --sdk "$SDK" --jdk "$JDK25" --private-dir "$NEW"
python3 -I qa/engine_intake.py verify --aar "$NEW/candidate.aar" --sha256 "$PIN"
```

1. Baseline runs the pinned library job body under an empty environment. It retains
   nothing and may produce a different archive hash due to generated build IDs.
   Preserve the job's numeric/hash evidence, not private paths or logs.
2. The private run uses the same pins, artifact installation, ARM64 native witness,
   Java witness and offline library-only task guard. It additionally checks 14
   exact preimages, applies the reviewed frontend patch after the three-site change,
   verifies every postimage and checks the actual packaged JS, prefs, JVM constants
   and native files. A failure, including stock JS inside an artifact build,
   means HOLD. Do not edit compiled artifacts. The output directory must not exist.
3. Repeat the private run in an independent environment. Compare source, flags,
   uncompressed entries, classes, JS, native hashes and dependencies. Investigate
   any drift; review the issuer and build record before selecting an independent
   exact `PIN`. Never approve a hash just because the producer printed it. The JSON
   record is not a signature. Preserve [source and notices](../NOTICE-GeckoView.md)
   and the exact patch under the original Mozilla terms. No maintainer/update
   commitment or distribution clearance is inferred.

The historical job targets a library **debug** variant. Its success does not
clear release-mode security, debug capabilities, manifest exposure, consent,
native initialization, DEX optimization or compatibility. Review all of these
on the exact candidate. No build here signs, installs or authorizes any APK.

For the separate consumer, Gradle 9.6.0, JDK 21, AGP 9.5.3, Android 37.2 and
build tools 36.0.0 were used for inventory. `gradle --offline inventoryDependencies`
inside `qualified` compares the non-engine runtime to 51 reviewed local hashes;
there is no stock GeckoView coordinate. After admission only, use
`gradle --offline compileReleaseKotlin -Privet.gve.aar="$NEW/candidate.aar" -Privet.gve.sha256="$PIN"`
to check the release source set with the actual engine. The secondary project
uses the full qualified manifest, IPC sources and release adapter, never the
inert factory. Verify the dependency origin independently, including FIDO and
media libraries. No compiler, device, release signing or adapter success follows
from dependency inventory alone.

## Source controls

[Firefox Android 162](https://github.com/mozilla-firefox/firefox/tree/28eab01ab96ba4885f9f693a946bf027b7d15658)
tree `2495f811483ce8b540cf5bdda1f170dfc8b12530`. For offline controls, provide the
15 pristine files named in `engine_intake.py` and `quiet-frontend.json`, the
reviewed [API classes](../NOTICE-GeckoView.md), platform and the 51 pinned
dependencies in Gradle's modules cache. The control copies only those source
files into a disposable tree, then runs the same checks before and after patching.

```sh
python3 -B qa/engine_source_controls.py --source "$FIREFOX" --platform "$ANDROID_JAR" --api "$API_JAR" --dependency-cache "$GRADLE_USER_HOME/caches/modules-2/files-2.1"
python3 -B -m unittest discover -s qa -p test_engine_lab.py
```

| Source review | Finding and response |
|---|---|
| GeckoSession.java:733, 1012, 1059 | Keep the three callback registrations and calls; remove their pre-callback address logs. File URI diagnostic at 6382 is under constant-false DEBUG, not a normal navigation path. |
| ContentInputStream.java:41–63, 157–166; PromptController.java:163–167 | Stop interpolating provider URI, exception text or entire prompt objects. Check provider/intent errors, translation origins, issuer decoding and DRM failure messages too. |
| GeckoHlsPlayer.java:57, 777; GeckoHLSResourceWrapper.java:17, 45 | Unofficial artifact builds can turn debug logging on. Disable these debug switches, URI details and the player exception, without masquerading as an official build. |
| GeckoViewNavigation, GeckoViewProgress, LoadURIDelegate modules | Remove address/data diagnostics on events, redirects, malformed targets, progress and new-window paths. Disable both Android debug/warn forwarders in GeckoViewUtils, including the console variant independent of the logging pref. No-op proxies preserve property assignments. |
| GeckoRuntimeSettings.java:533–535, 778–783; geckoview-prefs.js | Disable console forwarding before startup as well as in the adapter. Disable WebAuthn and conditional mediation in packaged prefs. Verify the WebAuthentication.webidl gate and absence of PublicKeyCredential in the secure-context fixture. Never test with personal accounts. |
| xpcom/base/nsConsoleService.cpp:316, 349, 402 | Logcat branch depends on consoleservice.logcat. The separate PageMessages MOZ_LOG path and other third-party or native logs are not proved silent by that pref. No native changes. Check all processes, system surfaces and crash artifacts, including exceptional and delayed paths. |

## Physical system-log challenge

This is a **lab operator** procedure, not an owner-phone checklist. It uses no app
test harness, launch extras, page injection or developer switch. Require two clean
dedicated physical ARM64 lab devices physically and network isolated from all
external services. No personal apps/accounts, secrets, real Google, private user
pages, cloud keyboard or external telemetry. Keep the user device untouched.
The expected signed pair and a separate exact stock-positive control must already
be installed and independently reviewed; the control should differ only by its
rejected engine. Check package/signature, installed DEX, library-to-package build
provenance, process mappings and normal release flags outside this script. If any
are unknown, stop. The AAR hash is a build input; it cannot be derived from a
D8-transformed package by this scanner.

Before capture, configure an isolated DNS/TLS gateway for
`https://browser.rivet.test/` with normal trust and no certificate exceptions.
It must forward only this host, retaining the Host header, to the operator's
loopback port 18443. Disable request logs, caching and external egress. No TLS
bypass, public deployment or special production app trust. If normal trust or
read access to every required log buffer is unavailable, stop.

```sh
python3 -B qa/gecko_log_gate.py scan --private-isolated-lab \
  --candidate-device "$CANDIDATE" --stock-device "$CONTROL" --aar "$NEW/candidate.aar" \
  --main-sha256 "$MAIN" --browser-sha256 "$BROWSER" --engine-sha256 "$PIN" \
  --stock-sha256 "$STOCK" --output "$NEW_RECEIPT"
python3 -B qa/gecko_log_gate.py verify --receipt "$NEW_RECEIPT" \
  --main-sha256 "$MAIN" --browser-sha256 "$BROWSER" --engine-sha256 "$PIN" --stock-sha256 "$STOCK"
```

- Open the fixture root manually on the indicated device only after each cue.
  The gateway must not cache or replay completions. Stock must leak a fresh
  synthetic target with GeckoSession tag and the browser PID both before and
  after the candidate run. A shell marker never satisfies the stock control.
- Five candidate challenges: redirected secret-free randomized path/query/fragment
  with console output, HTTP 404, failed subresource, renderer-only turnover,
  whole-browser stop and reopen. Follow the lab prompts for process death. Do
  not uninstall, clear app data, use personal profiles or supply a real URL.
  Turnover checks require distinct observed PIDs; the child case preserves the
  original browser PID. Confirm the intended active renderer and normal visible
  rendering independently. The local HTTPS fixture's own script confirms arrival
  and exact final location, not human usability.
- The collector streams binary logcat from all accessible buffers without PID or
  tag filtering. Random seals bound every step plus a 15-second drain. It checks
  raw, escaped, percent-encoded, UTF-16-like and common base64 interiors, plus
  adjacent pieces from the same PID/thread/buffer. No raw logs, tokens, device
  identifiers or addresses in the receipt. Truncation, unsupported framing,
  reported drops, missing controls, wrong process coverage, leaks, or uncertainty
  mean HOLD. Buffer loss that the OS never reports cannot be ruled out by a
  marker. Review capture coverage and all other OS-visible sinks separately.
- Matrix SHA-256 `980712ba04c75376a7fb6e40adf385c52baea847ba14f2bc2a10bc02e85bbd4e`.
  A count-only receipt validates its shape and pinned identities, not its
  authenticity or all possible pages. Require independent observation. Repeat
  after any relevant byte or environment change. Never treat this as approval
  for a real page, sign-in, agent access, distribution or release.

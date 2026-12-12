# Historical URI leak · hold E1

The [reviewed stock pin](../../NOTICE-GeckoView.md) is a **negative control**.
Both the original and Quick ARM64 probes registered Navigation, Content and Progress
delegates. In this pin, GeckoSessionHandler routes events to a registered delegate's
handler. The URI-bearing log precedes application callbacks; changing Rivet callbacks,
turning off web-console forwarding or removing fixture tokens from URLs does not fix it.

| GeckoSession.java | classes.jar via javap | Both companion DEX files via dexdump |
|---|---|---|
| 733, Navigation | $4: getString 26, Log.d 35 | 001d → 002b, before LocationChange test 002e |
| 1012, HangReport | $7: getString 26, Log.d 35 | 0013 → 0021, before onSlowScript 002c |
| 1059, Progress | $8: getString 26, Log.d 35 | 0013 → 0021, before PageStart test 0024 |

Offsets are decimal JVM bytecode and hexadecimal DEX code units within the typed
handleMessage methods. The message key is `uri`. HangReport need not carry one.
Navigation and Progress do. Two old private fixture addresses contained the same
disposable capability. This explains a concrete leak path, not which four matches
the aggregated phone receipt counted. Quick changed the fixture; both DEXs still
log addresses. Neither a zero-match run nor a release build flag is a privacy proof.

All 15 ARM64 .so files matched by basename and SHA-256 across AAR and both probes
(libxul.so `abc1891861025721d378af644ed085bdd6e6ebcf34231e439a3482b8e538f153`).
Identical files say nothing about safe native logging. Other Java paths to review
include ContentInputStream errors, file-URI handling in GeckoSession and media,
intent and exception diagnostics. Check actual build guards and reachability.
Do not infer that every source log survives compilation or leaks a web address.

## Review-only source change

The patch is not a build input. On a clean copy of Mozilla release revision
`9fa68de01c402c443a7c85fd9b4d5f6ca3405a07`, check the preimage against the notice,
then run `git apply --check` on `redact-android-uri-logs.patch`. An isolated source
application should remove exactly three log calls, retaining all event registration,
navigation, progress, hang callbacks and unrelated diagnostics. No bytecode or APK edits.

- Patch SHA-256: `899f8742f72cdbc4de2467f5b71623289e88ab4594944da88fa6c543096a0afc`
- Resulting GeckoSession.java: `281df449cb8cdeaf60a3f08b6814ad49049ad5be6c5eb32395196b65eb16823d`

## How the hold can end

1. Prefer a maintained official artifact that removes these data flows at source.
   Recheck the exact source, metadata, AAR, dependency graph and final optimized pair.
   Do not substitute an older build or assume a later version fixed it.
2. Otherwise a named maintainer must reproduce the [Mozilla Android build](https://source.firefox.dev/docs/mobile/android/index.html)
   from reviewed source on a suitable builder with a narrow, audited change. Record
   immutable source/toolchain inputs, patch and outputs, verify a repeat build, supply
   matching source/notices, and obtain review. Mozilla's [Linux prerequisites](https://source.firefox.dev/docs/setup/linux_build.html)
   specify at least 30 GB free. The E0 machine has a 20 GiB volume, less than 1 GiB
   free during review. Cached Android SDK 37.2 is not a Firefox build environment.

Both routes require an assigned owner and accepted response times **before** first
distribution. Proposed minimum: review [Mozilla advisories](https://www.mozilla.org/en-US/security/known-vulnerabilities/)
daily and at each candidate, triage critical fixes within 24 hours, follow every
supported release, hold affected builds immediately and keep them held until a
reviewed replacement passes. No owner or update commitment is assumed here.

Before any real page, review exact release-mode AAR, DEX, native processes and both apps.
Use disposable canaries in an isolated lab for full addresses, redirects, failures,
child-process death, restore, crash files, logs and other OS-visible sinks. No console,
remote debugging, telemetry or crash upload. Missing coverage or any disclosure means
hold. Do not filter or redact logs after writing. Manual browsing is included. Live
model, human takeover and authenticated access require their own gates beyond this one.

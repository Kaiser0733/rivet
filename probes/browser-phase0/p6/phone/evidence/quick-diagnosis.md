# Quick repair evidence boundaries

The shipped build at b4df4724 had an owner-reported privacy FAIL in both tasks: 4 matches across 10 sampled channels. Its receipt offered only the match total. A reported one received save and one write; B reported no received save or write within its observed window; both separate write controls were 1/1. Neither was an independently sealed proof. Counts establish neither which sink contained the values nor four distinct leaks. Keep prior fails and the incomplete run as-is.

## Known source defect and bounded hypothesis

The shipped private navigation URI included a fresh private route capability. In the stock pinned [GeckoView 162 Java sources](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/162.0.20261204170453/geckoview-162.0.20261204170453-sources.jar), GeckoSession's navigation and progress handlers unconditionally log event URI at DEBUG when those delegates are installed. Private login and mixed both ran through these delegates. One top-level LocationChange plus one PageStart per page is consistent with four exact private-route matches in the companion PID's observed log. **The shipped count cannot prove this attribution.** Do not drop the detector, change the match threshold, discount these occurrences, or treat DEBUG logs as benign.

This is independent of the terminal-ledger problem. The old fixture could mark an accepted preconnection incomplete on initial read timeout before a first request, then discard the socket even if the peer would later close without any HTTP bytes. This is a reproducible reason for false incompleteness; the owner's old line does not tell us which gap actually happened. Under the new approach, only actual EOF with no request is empty; an unresolved idle, partial, timed-out, truncated, or late receiver still cannot prove zero. A graceful producer quiesce after actual rebind is a prerequisite, not itself proof of socket drain.

## What each name means

- **binderIn, binderOut**: actual approved-caller AIDL envelopes; capture refusal is only a bridge refusal.
- **geckoPortIn, geckoPortOut**: known WebExtension port data received from safe pages, and native messages sent to the renderer. **protectedPortIn**: protected witness port messages; only typed counts or a synthetic login proof, no raw credential or page. **protectedPortOut**: the fixed one-shot synthetic sign-in press request, with no URL or account data.
- **stubIn, stubOut**: exact serialized fixture-only buffers the on-device deterministic stub consumes/returns. Not a model, model provider or a production agent input.
- **originIn, originOut**: bounded, independently captured loopback fixture HTTP request and response buffers, not Android-wide socket capture.
- **companionLog**: selected own-process logcat bytes only, bracketed by in-process markers. A live start/end marker does not prove whole-device log access or all Gecko content-process logs.
- **appFiles**: bounded selected app-private diagnostic files sampled by its polling monitor; absence in that sample does not cover system crash/capture files or private profiles.
- **clientLog, net, capture, geckoLog, crash, diagnostics**: no implicit coverage. Zero samples are not "clean." The one-line output omits unsampled channels rather than claiming them. If there are counts in any sampled category, they keep their name; unexpected categories are held in a count-only bucket and cannot silently pass.

The [Android flag reference](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE) explains why a secured browser window rejects screenshots. Android's [Recents-only API](https://developer.android.com/reference/android/app/Activity#setRecentsScreenshotEnabled(boolean)) and [Logcat documentation](https://developer.android.com/tools/logcat) have different boundaries. Quick does not remove either protection and needs no screenshots. The regular browser selection/clipboard menu is blocked on this covered fixture. Privileged accessibility or OEM captures are not proven by covering a view or using a secure window.

## Reproducible controls

The redacted shipped/fixed idle JIT pair here uses otherwise identical real connections and a peer that sends zero bytes then orderly FIN. The desktop Gecko pair also did real login and Save with the shipped and repaired Java origins and the same idle-socket treatment; the older code had a gap despite the same 1/1 saved state. These tests are not the phone's historical trace or Android GeckoView/Binder evidence. Host unit checks separately reject sockets that do not actually finish, truncated inputs, delayed and queued Saves, and audit truncation; the last changes evidence completeness, not the independent Save count.

The desktop private-host result used real Firefox and the Java responder with a test-only injection of the guard header on protected top-level requests. It observed two authorized pages, both independent HttpOnly CSS requests, no script-visible payment cookie, no guard header on the safe host, and no signed-link click. It does not verify Android GeckoSession.Loader or native leakage.

A pre-release Quick candidate missed registration of its fixed protected sign-in output stream. The new wiring check on that exact candidate fails 2 of 3 assertions; the repaired registry passes all 3 without changing the detector. A direct JVM invocation of the actual old Vault scan (minimal Android JSON/Base64 wrappers only) threw before dispatch; the patched method counted both a clean buffer and a separate planted fake match as 2 samples / 1 match. Neither raw value was emitted.

# Build 46: four phone fixes

**Ready to retest, not a phone pass.** Base `2fde324c33622163ea4e87dcaececc46538abdc3` has the same Android sources as `4e996f77`. Tested tree: `381699dacddd97d6487aeb819307bb614f3fcbd7`. Only these two reports follow it. [Previous E source checks](report-e-source.md).

## Phone retest

1. **Chat.** Send in Q1, move to Q2 and send, return to Q1, send twice, reopen and send again. Rivet now reuses an unchanged grant. Each visit loads the current folder’s instructions without old prompts or alarm permission. For a return already blocked on Build 46, use **Open Projects → Move this chat → select the same folder** after the warning. That keeps the transcript, starts fresh and never resends a blocked prompt. Changed permissions during confirmation still block.
2. **Shell.** Compare `$RIVET_WORKSPACE`, `$PWD` and `pwd -P` at root. All three should name the same physical folder. Run `rivet-session`, then `cd` into a subdirectory. Only the workspace stays at root. After `rivet-reset` all three should match again.
3. **Alarm.** Use **AI alarm → Test in 1 minute**, once with Home and once with a swipe from Recents. Stay out until the alert or two minutes past the target. A matching timer can finish the local check if Android delays its job. Passing requires a saved reply in that window while hidden. A brief return before the target no longer spoils a later hidden interval. Real model work still requires the network job.
4. **Browser.** Open a plain HTTPS path and a second site. Try a third tab (blocked). Switch while typing, then compare with closing a tab. A stale keyboard edit can’t erase the new address. Paused tabs offer only the site home; queries and fragments stay blank. Tap **Go** to request a page. Brief Home should keep a live visit. Severe pressure, idle shutdown or cold restart can still drop it. Signed-in agent access remains off.

## Evidence

- **Host: 113/120 → 120/120.** Same 14 classes, Kotlin/JUnit replay on the parent Gradle runtime. `MovedChatCompactionJiTTest`: two blocked returns. `BuiltinShellJiTTest`: one logical vs physical root mismatch. Its corrected fixture aliases the app directory, not the protected mirror. `AlarmCheckWakeJiTTest`: two received timers left pending, a stale return flag and a false pass 125 seconds late.
- **BrowserWindowTest: 6/12 → 12/12.** APIs 28 and 35 each failed on path parking, stale input and background trim. Inert debug and release each passed 129/129 (19 suites). Gecko API-only debug and release compiled, with activity, factory, engine and delegate classes checked.
- **Inherited assertion:** The parent and first combined run both failed `TermuxVisibilityTest:28`. E already lists the companion and Termux. The old test expected Termux alone. Exact two-package equality now passes 2/2 vs 1/2. Missing either, extra and duplicate entries were rejected. No manifest change.
- **First full attempt:** Stopped after 11 updater checks exhausted the 640 MiB test JVM. No complete app result. A Compose tap also timed out. The unchanged `ChatPackPickerTest` passed 4/4 twice in isolation.
- **Full rerun:** 2,812/2,812 app checks (473 suites) and 2/2 terminal-emulator checks passed in 13m 47s. No failures, errors or skips. One 1,536 MiB worker recycled every 220 classes. Both merged manifests set `ALARM_TRIAL=true`. Python passed 138/138 scripts and 25/25 browser checks. Both native shell checks passed. Focused counts overlap the full suites.
- First move and reopen held the same request estimates (7,796 and 7,961) and message bytes (1,301 and 1,407), no extra helper. Competing timer/job calls saved one reply per ticket in a separate three-ticket check.

**Not verified:** signed upgrade, phone picker and keyboard, Samsung wake timing, Android process death, live Gecko rendering or memory, provider traffic, cache or billing. No APK, signer change, version bump, merge or release.

## Replay

JDK 21, SDK 35, Gradle 8.13, Kotlin 2.1.10. For the parent replay, copy only the changed tests except `TermuxVisibilityTest` into a disposable base checkout. Then repeat on the repair branch. The browser tests use an inert engine.

```sh
init=$(mktemp --suffix=.gradle)
trap 'rm -f -- "$init"' EXIT
cat >"$init" <<'GRADLE'
allprojects {
    tasks.withType(Test).configureEach {
        maxHeapSize = '1536m'
        maxParallelForks = 1
        forkEvery = 220
        jvmArgs '-XX:ActiveProcessorCount=3'
    }
}
GRADLE
./gradlew -I "$init" -PrivetAlarmTrial=true :app:processReleaseMainManifest :app:testDebugUnitTest :terminal-emulator:testDebugUnitTest
(cd rivet-browser && ./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest)
```

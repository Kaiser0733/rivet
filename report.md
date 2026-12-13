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

## Follow-up: large manual `/compact` and duplicate Plan requests

Base `61460ad1e4caa978dd34a5be5b607a56e4c38d08`. Tested tree `3f6e8948c465fc71a933c7e149bdc2ff43f35335`. The report above describes the earlier four repairs. Its full-suite totals do not include this follow-up.

### Manual compaction

The planner kept half the reducible history. The checkpoint was already small. Large manual cuts now aim for 74,000 estimated input tokens, checking the whole request against 80,000 where feasible. Small-window and automatic sizing stay unchanged.

For a deep manual cut, Rivet tries a local reduction, then at most one bounded helper pass. The preview marks omissions, masks decoded tool targets and keeps tool pairs together. A shortened digest cannot authorize deleting original events.

Composer → `/compact` → meter → SQLite reopen. Same 1,050,000-token window and scripted provider:

| Measure | Base | Repair |
|---|---:|---:|
| Estimated input before → after | 487,949 → 246,059 | 487,949 → 73,199 |
| Encoded checkpoint, bytes | 6,512 | 6,512 |
| Sequential helper calls | 4 | 1 |
| Helper user-message bytes, summed | 296,946 | 98,266 |

A pinned question or unfinished tool exchange can exceed 80k. A 260,008-character question survived intact (95,671 estimated tokens). A trailing memory update no longer lets the newest tool result be shortened.

### Retry costs

Native Plan chat and workers stop if removing unusable tool markup leaves an empty reply. HTTP 429 with the exact structured `subscription_sharing_usage_limit_exceeded` code stops even under a generic throttle type. Similar codes, message text alone and per-minute throttles still allow retries.

Both loopback chat cases went from 2 requests to 1. The malformed reply still recorded 30 input and 4 output tokens. Usage on rejection was unknown, not zero. The scripted Plan worker dropped from 6 usage receipts to 1; its non-Plan control stayed at 6.

### Local evidence

- **Compaction:** `chat.ManualCompactLargeJiTTest` and `chat.TaskCheckpointTest` passed 8/16 on the base and 16/16 on the first repair. The added trailing-memory case failed on both. All 17 passed on the final tree. The original failures covered sizing, helper count, archive pressure, pinned user/tool floors, masking, cancellation and multilingual history.
- **Retries:** 82/85 → 85/85 over nine classes. The three parent failures were the two chat cases in `PlanCacheJiTTest` and the Plan worker in `SubagentEngineTest`.
- **Together:** 247/247 across 32 classes: 122 compaction, 85 retry, 40 other controls. No failures, errors or skips. Offline `:app:testDebugUnitTest`, `rivetAlarmTrial=true`. Counts overlap. Eight standalone spend failures cleared when the full Gradle runtime restored the missing price table.

### Deferred to G

Build 46 and `61460ad1` had identical native tool arrays on reopen (41 tools, 14,029 bytes) and wake (14 tools, 5,908 bytes). A stored 90,000-character reasoning trace raised one estimate from 5,274 to 35,301 without changing the 14,065-byte outgoing body. That is an early-compaction risk, not extra billed input.

Measure provider estimates, media, tool outputs and the first prefix change. Match cold/warm runs by model, effort, account route, workspace, task and quality. Count fresh/cached input, output, failures, workers, retries and helpers per success. Quota percentages from different models are not comparable.

**Not verified:** real summary quality, phone latency, cache hits, quota or cost parity. No live provider, remote CI, APK, signing, merge or release here. After clearance, retest a long disposable chat: note time and meter, run `/compact`, reopen and ask a follow-up. Check the latest instructions, tool exchange and original transcript.

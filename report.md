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

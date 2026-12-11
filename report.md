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

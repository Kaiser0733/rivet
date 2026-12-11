# Batch A: replay the parent comparison

This is a focused JVM comparison, not the full suite. The old 25-red/24-control ledger is withdrawn. hb reported ten behavioral reproductions, 15 changed test files that could not compile on the original parent, and three cases that failed during setup on both sides. Those groups use different units (files vs. methods). Do not add the ten to this matrix: this reruns the same finding families, not a disjoint set.

**Measured on 11 December 2026:** the parent compiled and ran 29 methods: five passed and 24 failed at their declared assertions. The candidate ran the same 29 and passed all of them. Neither leg had an error or skip. That gives **24 red-to-green witnesses and five green controls**, not 49 matched tests. The private worker-journal family (J05) remains candidate-only. See the [case-by-case receipt](results.json).

## Run it

From a clone with the parent, original PR commit and audit-fix branch available:

```sh
python3 scripts/batch_a_jit/check_verdicts.py
python3 scripts/batch_a_jit/run.py --candidate HEAD --out "$PWD/jit-evidence"
```

Use Python 3.12+, a JDK/Android SDK that can run this repo's Gradle 8.13 app tests, and enough space for a clean build (the two legs run one at a time). The output directory must not exist yet. Run from a full clone if Git cannot archive a partial or promisor checkout. A shallow clone needs the objects for `f33690189d7c19269a84de97689f42f70e6f8ec0`, `b234ff4fba4c3bff8099e705509aa7b82b22e93d`, and the integrated audit-fix branch. Without `--candidate`, the candidate is the original PR commit, not the current tree. The script never checks out, resets, or edits the caller's working tree, and doesn't invoke a fetch or push.

For an already provisioned offline host, pass `--gradle /absolute/path/to/offline-gradle`: a wrapper that invokes Gradle 8.13 with `--offline` and a Gradle init script setting Robolectric's test-JVM `robolectric.offline=true` and `robolectric.dependency.dir` to the instrumented SDK jars. Keep the normal Kotlin/Android toolchain (audited: Temurin 21, Kotlin 2.1.10, Android SDK 35). Pinned dependencies may have to be downloaded once on a fresh host. Tests use fake providers/Android callbacks and two localhost HTTP fixtures, not user keys, real phone services or remote model calls.

To repeat the measured pair rather than the current branch tip:

```sh
python3 scripts/batch_a_jit/run.py --candidate 6a0e9bbbe6f07360e352f79c33f9697ed212934b --out "$PWD/jit-6a0e9bb"
```

Compared with the original PR tip, `6a0e9bb` changes three test files only: `CoordinatorBudgetTest.kt`, `LocalTreeForTermux.kt`, and `TermuxSharedProjectTest.kt`. No application or build file differs. The runner also records the Git trees and a source fingerprint (tracked paths/modes/blob IDs outside the replaced test directory plus all overlaid path/SHA-256 pairs), so one can check whether the projected inputs match. The audit used that command with an offline Gradle 8.13 wrapper, `--max-workers 1`, in-process Kotlin, a 1536 MiB Gradle heap and preinstalled Robolectric jars, not a device or release build. The parent and candidate Gradle logs are `parent/gradle.log` and `candidate/gradle.log` below the chosen output directory; the corresponding XML files are beside each log.

## Read the receipt

The runner exports each named commit into an empty temp directory, leaves out the unrelated app test sources, copies the **same** test and helper source bytes onto both, then runs `:app:testDebugUnitTest` with each fully qualified method from [cases.tsv](cases.tsv) as a Gradle `--tests` filter. Application code is never overlaid. Logs, complete original JUnit XML, source hashes and a named `results.json` are written to the output directory. The checked-in [measured result](results.json) identifies the actual tested commits.

Only a failure of the **declared assertion**, in the declared JUnit method (or its shared HTTP assertion helper), followed by a candidate pass counts. An absent XML case, compiler error, fixture error, timeout, skipped test, unexpected pass, wrong assertion, extra method or failing candidate cannot produce a successful replay. Two green runs count as a control only for a method declared as one. The verifier self-tests exercise these rules and aren't counted as app tests.

The frozen original sources are in [sources.tsv](sources.tsv). `*` means the complete file from `b234ff4`. A range keeps complete selected methods and their common setup/helpers; it does not change the tested method body or choose different code per leg. `-1` is the class's closing brace. For example, the action class omits the unrelated branch-only native-dispatch marker test; the worker class retains the actual retry/reopen wire assertion, not its branch-only worker-journal constructor. The settings test under `fixtures/` uses real UI on both revisions rather than a private settings-store API absent on the parent. The test-only local documents provider uses the explicitly pinned repaired Git blob **on both legs**: the same physical temp directory can have a symlink spelling on some hosts. Its setup failures are not Batch A product failures.

## What each comparison means

Method names and required failure text are in [cases.tsv](cases.tsv). The short labels below map the old report to observable behavior:

| ID | Where the old code must fail |
|---|---|
| J01 | The competing same-conversation owner displaces the first. The failed assertion is the first ownership check, `SessionRunRegistryTest.kt:25`. |
| J02 | The displayed five-minute-old approval is still accepted. |
| J03, J06 | One fake write occurs after grant withdrawal during receipt persistence (ordinary edit and reviewed memory, respectively). |
| J04 | The projectless turn does not return the expected durable-journal refusal. That is the first failing parent assertion; the parent does **not** reach the later launch-count assertion. |
| J05 | **No matched parent witness.** The intact/missing/malformed private worker journal cases in `SubagentEngineTest` use branch-only journal and parent-authority hooks. Neither a compile error nor replay in a different loop proves this independent worker case. |
| J07 | The newer project mirror overwrites the unresolved private receipt. |
| J08, J09 | The fake chooser receives an offered fixture file; the capture reaches a project-save callback after withdrawal. No real file upload or phone capture. |
| J10 | Cancellation, interrupted dispatch and unknown outcome collapse into the wrong activity states. |
| J11 | Archive topics include app observations, not only the human question. The fixture first verifies the notes remain available, the harmless denied operation was not executed, and the tool pair remains intact. |
| J12 | Prior bound-project text appears in the captured attachment-only request. |
| J13 | A supplied display-model name appears in the default instruction. |
| J14 | The actual Settings page has no prompt-editor entry. On the candidate, the same test then saves Blank, cancels a Custom edit and checks Blank after reopening. The parent cannot reach those later controls. |
| J15 | The compact local prompt omits the supplied system section; no model generation. |
| J16 | Request two changes the already-sent worker system text. The candidate also checks serialized message/tool prefix and the resumed request. This is not a paid cache hit. |
| ROUTE-Q, ROUTE-R | A queued draft goes to a changed fixture route; a removed saved receiver falls back to the active one. |
| UNKNOWN | With a typed unknown receipt and a new call ID, the reopened **agent loop** dispatches a fake operation again. This is not J05. |
| TIMEOUT | One command with a missing result starts three times, instead of once. |
| MAIN, FOLDER, SANDBOX | An inert dispatch counter receives one Android/managed-process handoff after withdrawal. |
| HTTP, TITLE | A fixed local receipt GET reaches the loopback socket once after native grant loss, during an in-turn send or automatic title. It carries no file contents or credentials. |

Five separately counted controls: distinct commands retain the existing timeout latch; a current Termux grant sends once; a current sandbox grant starts once; current native grants allow the main and title loopback sends. Later assertions in a method are **not** additional controls or extra parent failures.

The data-epoch/prompt stores, hosted prompt-serializer permutations, exact local template guard, selected worker recipient, and missing/malformed worker journals have additional candidate coverage. They are not parent evidence in this matrix. The full-suite count is independent; neither these 29 method runs nor earlier overlay counts should be added to it. No physical handset, real provider cost, cache hit or production egress guarantee was measured here.

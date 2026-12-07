# Starter re-fire fix

Branch `fix/starter-refire`, based on `bde5ff1f` (current `main`, Rivet 2.1.0).
Fix commit `64338441`. No version, updater, APK, or release changes.

## What changed

`app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt`

- `openProject` now records the id of the session it just created for a starter install:
  `starterAwaitingOpenFor = createdId`, set only after `store.create(...)` returns.
- `openPendingStarter()` is gated on that id matching the current session. It clears the id
  immediately before `startTurn`, so the starter opens once.
- `changeSession` clears `starterAwaitingOpenFor`, so switching away and back cannot re-fire the
  brief.
- The retry paths call `openPendingStarter(allowRestored = true)` for a user-pressed Retry on an
  empty transcript. That bypasses only the automatic gate; the user action is not an auto-open.
- `ChatScreen.kt:212-214` is unchanged. It remains the fallback that observes the post-install
  state transition and config changes. Deleting it would leave the install dependent only on the
  direct call at `ChatViewModel.kt:1092`; keeping the effect and gating it is the smaller safe
  change. A bare boolean was not enough: if a switch happened before the first turn started, a
  boolean could survive and fire when the user switched back. The session id plus the
  `changeSession` clear makes "current interaction" exact.

`app/src/test/java/com/kaiser/rivet/chat/StarterRefireTest.kt` (new, the JiTTest)

- `restoredStarterBriefDoesNotStartOnOpen`: seeds a bound session whose only event is a
  `StarterBrief`, loads it through a fresh `ChatViewModel`, calls `openPendingStarter()` (the call
  the screen effect makes), and asserts no model request and no streaming state.
- `switchingToARestoredStarterBriefDoesNotStart`: starts on a normal session, switches to the
  starter session, and makes the same assertion.
- `aStoppedStarterInstallDoesNotFireAgainAfterRestore`: installs a starter through
  `startStarter`, asserts the install fired exactly once, cancels the run before an assistant
  message is saved, creates a second `ChatViewModel` over the same store (the reopen), and
  asserts the stopped brief-only session starts no second run.

## Fix choice and why

The brief is a durable hidden `StarterBrief` event. The bug was not a "default starter"; it was
that any session containing that event looked pending until a visible message existed, and
`ChatScreen` called `openPendingStarter()` on every restore and switch. The fix makes the pending
state an install event owned by this process, not a property of the saved transcript.

`starterAwaitingOpenFor` is an in-memory session id, not a persisted flag. Process death loses it,
which is intended: reopening an unopened starter must not start a run. The session and its brief
remain in the database; the user can pick the starter again.

The Retry exception is deliberate. A failed starter turn can leave only the brief; without the
exception, the Retry button on that error would call the gated method and do nothing. Pressing
Retry is a user action, not an open/switch auto-fire.

## Test evidence

Gradle could not run in this sandbox: the Gradle daemon starts but the client cannot receive a
message (`Could not receive a message from the daemon`), with both the wrapper and a clean
extracted Gradle 8.13 distribution and a clean daemon registry. The repo's custom JUnit/Robolectric
runner was used instead, with the cached Kotlin 2.1.10 compiler and the existing debug/test
classpath.

### Parent-red

The new test was compiled against the **parent** production classes (`bde5ff1f`, before any fix)
and run before the fix was written. Log: `.starter-fix-parent-red.log`.

```
Tests run: 3,  Failures: 3
java.lang.AssertionError: restoring the starter session started a run
    expected null, but was:<ChatUiState(... streaming=true ...)>
java.lang.AssertionError: switching to the starter session started a run
    expected null, but was:<ChatUiState(... streaming=true ...)>
java.lang.AssertionError: restoring the stopped starter session started another run
    expected null, but was:<ChatUiState(... streaming=true ...)>
```

The third test passed its "fresh install fires exactly once" assertion before failing on the
reopen, so the parent showed both halves of the bug: install fires, reopen fires again.

### Branch-green

Final code `64338441`, compiled with the cached Kotlin compiler. Logs:

- `.starter-fix-branch-green.log` — `OK (3 tests)` (`StarterRefireTest`).
- `.starter-fix-chatvm.log` — `OK (115 tests)` (`ChatViewModelTest`, including the existing
  `starterUsesTheEmptyBoundProjectAndRunsTheBriefWithoutAPicker`, which proves the fresh install
  path still runs).
- `.starter-fix-related.log` — `OK (18 tests)` (`StarterInstallTest`, `StarterCatalogTest`,
  `StarterChannelTest`, `StarterGalleryContentTest`).

Narrower compile check: the fixed `ChatViewModel.kt` compiles with no errors against the existing
module classpath. Its four warnings are pre-existing: three always-true null checks and one
kotlinx-coroutines opt-in warning. No warning comes from the added code.

### Not verified

- **Full `:app:testDebugUnitTest`** did not run. The Gradle daemon handshake failure above blocks
  the Gradle test task in this session. The 136 focused tests are real and were run; CI should run
  the full suite before merge.
- **`HomeStarterBindingTest`** (Compose card test) could not run with the manual runner. It needs
  the Gradle-merged manifest and the `ui-test-manifest` activity; the manual runner has only the
  app's plain manifest, so Robolectric fails with "Unable to resolve activity for Intent ...
  androidx.activity.ComponentActivity" before any test code runs. This is an environment gap, not
  a production failure. The ViewModel install path it exercises is covered by the existing
  `ChatViewModelTest.starterUses...` (in the 115 green tests) and by the new test's first install
  assertion.
- **Real process death** is simulated by creating a second `ChatViewModel` over the same
  `CodingSessions`; the process itself is not killed. The database state (brief-only session,
  active) is the same.
- **Retry on a brief-only session** has no dedicated test; the 115 `ChatViewModelTest` tests pass,
  but none covers a Retry press on a restored starter session. The code path is explicit and
  small (`allowRestored = true` at the two retry call sites).

## Files changed

```
app/src/main/java/com/kaiser/rivet/chat/ChatViewModel.kt      +19 -5
app/src/test/java/com/kaiser/rivet/chat/StarterRefireTest.kt  +218 new
```

No other tracked file was modified. `versionName`, `versionCode`, the self-updater, and the APK
were not touched.

# H main app: interaction contract

Inputs: phone verdict on 8f3e960e and marked screenshots 01, 02, 04–07. The **concentric-corners** skill is the geometry reference. Use the existing Rivet surfaces; for nested rounded elements use outer radius minus inset (e.g. 16 dp around a field inset 8 dp gives 8 dp). Keep existing typography and colors, 48 dp interactive rows, visible selected labels, one accessible action per control. Disclosures use the app’s motion policy, including instant transitions when motion is disabled.

| Entry / state | Action and visible result | Siblings and exclusions |
| --- | --- | --- |
| 01, new or existing chat | Sidebar, title / autonomy and New Chat stay. No alarm or Tools control in the header. | Keep the approval gate, composer, transcript and pending work. No hidden tap area. |
| 02, drawer | Browser then Chess with its own knight. Either Chess or /chess opens the board. Back returns to chat. | Tools remains a peer; its terminal and workers return to Tools. No Chess button inside Tools. |
| Projects, folder selected (also missing grant) | Clear working folder opens a new unbound chat. The previous conversation remains with its original folder. Reopen the app: the unbound selection persists. | Hide if unbound. Block while another folder change, restore or undo owns the view. Never move history, revoke access or redirect a running command. |
| Settings / About, More in companion | Staged test pair shares one source ID in About/More, with distinct Android version names. Unstaged builds have no test label. | No version or signing changes. Empty labels add no row. Only the packaging step supplies identity. |
| 04, system prompt | Select a mode; only Custom reveals text. Save targets new chats. An existing chat shows what it uses and can explicitly apply a saved difference. | No silent current-chat changes, no applying unsaved drafts or changing a running turn. Keep safety and secret warnings. |
| 05, credentials | Offline status stays visible. Expand How to use for the demo. Review, approve once or cancel. | No live key, no real request. Backgrounding must still cancel a pending review. |
| 06, providers | Active identity visible; expand connection actions, saved providers or add options independently. Empty state still permits setup. | No deletion on expand. Keep GitHub separate, local models managed from Models, errors readable even when collapsed. |
| 07, change model | See the default model first. Open models to choose the default and tick extra chat choices. Connection, limits/inputs, reasoning and advanced fields are secondary. New connections expose required setup. Save commits, Cancel discards edits. | Refresh catalog only on request. Never send secrets to a changed endpoint by selecting a model, hide inputs when folded, no model metadata crossing endpoints. |
| Chat selector | Open Model, search selected choices across providers, select one exact provider + ID. Back, search or cancel never switches provider. Empty results link to settings. | No auto-fetch. Preserve prior remembered choices, provider defaults, local models, chat-specific selections and per-model limits. Hiding from picker must not invalidate a saved chat. Do not list unavailable models. |

Flow walk: test narrow/light and dark, large text, reduced motion, repeated opening/back, empty and multiple providers with duplicate IDs across endpoints, a cancelled edit, a blocked grant and a live turn. Check the common chat path still works without opening settings or exposing credentials. Device-only outcomes remain for the combined APK.

## Test ID overlay

In the disposable stage checkout only, after verifying the exact source and before either Gradle invocation:

    (cd rivet && python3 -IB docs/qa/h-test-label.py apply "$verified_source_sha")
    (cd rivet && python3 -IB docs/qa/h-test-label.py manifest-gradle "$verified_source_sha") > "$RUNNER_TEMP/owner.gradle"

After building both, before the existing clean-tree check:

    (cd rivet && python3 -IB docs/qa/h-test-label.py restore "$verified_source_sha")

Use the generated init script for both existing owner-stage builds only. Check the
exact APK metadata for each app: code 46 with `2.2.0-h.<sha12>-rivet` or
`2.2.0-h.<sha12>-browser`, respectively. For the independent signer check,
embed the same literal expected names from the already pinned product SHA;
do not load verification code from candidate APKs or derive the ID from the
signer job. Package IDs, certificate and production app versions do not change.

The SHA must be the already pinned immutable commit, not an event ref, a user-supplied branch or a guessed revision. Either nonzero exit stops staging. Keep the existing clean-tree and identity checks. Confirm the literal label on both compiled resources, and on Settings → About and Browser → More. For this test pair, install the verified APKs manually over the existing apps.
The production updater's strict numeric parser may report an error on the
test-only suffix under Check for updates. At normal launch that error is not
a dialog: the launch reminder only displays a compatible release result.
Production builds and their updater are unchanged.

## What to check in the combined build

1. Start a chat in a project, then open the drawer while a turn is running. Chess is next to Browser. Back returns to the same chat; the original reply appears once. Repeat with /chess. Tools → Terminal → Back still lands in Tools.
2. Open Projects → Clear working folder. No folder is selected in the new chat, including after restart. Return via history to the first conversation: its folder, messages and grant still belong to it. Reopening the old chat intentionally reselects that project.
3. Settings → System prompt: save Blank, edit Custom, cancel. Blank remains selected. Applying to an existing chat is separate. In Credentials, expand How to use, choose a demo response and cancel review. Background a second review: no approval should survive.
4. In Account & providers, open only the active row, then Change model or connection. Open Chat models and choose an extra ID. Save. In chat, Model lists the default and that extra under the correct provider. Hide the extra and save. The list stops offering it; an earlier chat remains bound to it. Test duplicate IDs on two providers and a catalog with many unchecked models. No listing request belongs on the chat path.
5. On both installed apps read the staged source label. Compare it to the verified source revision, not the signing commit. On a non-staged build, no empty build row or separator should appear.

## Local evidence before integration

- Applied the new probes to the unchanged app from 8f3e960e: ten expected host failures across header, navigation, project, prompt, credentials and account/model flows. The focused Python source checks failed 12 of 43 there.
- On the UI candidate: 41/41 focused JVM tests across 14 classes, including Robolectric API 28 Compose interactions, active-turn folder isolation, persisted provider choices, legacy limits and duplicate navigation entry points. Python checks 43/43 (scripts.test_h_main_ui, scripts.test_redesign_navigation, scripts.test_improvements).
- Method: disposable Android debug host mirrors without the terminal NDK build; Gradle-compiled classes/resources plus final Kotlin/Compose overlays on the same classpath, direct JUnit. Not full integrated CI, release lint, phone or signing evidence. The database fixture emitted a CloseGuard warning; no failed assertions. No real account, key, provider traffic or paid turn.

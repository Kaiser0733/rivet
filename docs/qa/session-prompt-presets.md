# Session prompt presets

The owner screenshot shows one small chooser next to the new-chat composer
controls, not a gallery. Use Rivet’s existing neutral surfaces, **concentric-corners**,
real 48 dp touch targets and one subtle lock label. Built-in and custom entries
are separate. Only Standard, PTC, Minimal and Creator ship; none of the owner's
private names or templates ship.

| State | Expected transition | Side checks |
| --- | --- | --- |
| Old chat | Read-only Default; keep existing system prompt and provider behavior. | No Settings override. Legacy Custom and Blank remain read-only session snapshots; no synthetic overlay or added provider payload. |
| Empty/new chat | Pick Default, one built-in, or a user-made template. | Default preserves this chat’s original instructions. New chats, including a replacement after deletion, never auto-apply old global preferences. Minimal skips optional guidance. No new permission, skill, provider contact or dispatch. |
| Selected, first send races selection | Serialize selection and first eligible request. Only the selected exact revision, verified at dispatch, can go out. | Provider/settings/project denial before eligible dispatch does not bind the preset. Once a genuine provider request has been attempted, its failure, retry, reopening or compaction cannot change the selected revision. |
| Selection / first eligible send | Log each real changed selection locally as `agent-preset/selected`; do not log repeated picks of the same revision. Freeze the snapshot before provider I/O. The chip becomes read-only. | No second record, no prompt name/hash carried as a transcript instruction, no provider/profile switch changes it. |
| Custom edit/delete | The library changes for future picks only. | Selected and started chats retain their own snapshot, including the exact prefix/suffix. Reject duplicate names and built-in/global-name collisions. |
| Worker of a selected chat | Inherit the selected exact parent revision under existing eligible recipient checks. | Never broaden cross-provider disclosure, tool, shell, approval or workspace access. |

Standard leaves Rivet guidance intact. PTC suggests batching and shorter tool
returns only using already-available tools; Minimal omits optional guidance,
not safeguards; Creator suggests iterative design and testing, not new
plugins. Built-ins are declarative text choices, not permission modes.

Reference: inspected the owner-supplied `dsh-reference.zip` as text only
(`preset-registry.js`, `persona.js`, `agent-preset.js`). The registry projects
selected events, serializes the pre-turn change, retains generations and
binds children to the parent's exact generation. Scope-only persona rows
replace deployment persona sections and reject duplicate global ownership.
Rivet keeps that interaction and lifetime, not dsh's plugin system, tools,
global persona loader or runtime-context suppression.

A stale picker refuses a custom entry edited or deleted before that selection
commits. The read, validation and chat write are serialized against library
edits. Editing an already selected template changes future picks, not the
current draft snapshot. There is no Settings route, setup shortcut, Apply
button or second prompt writer. On upgrade, the preset library reads an
old saved prompt once. It preserves the text and waits for the user to pick it. A
full 24-row library has an extra slot for this import. An existing identical
preset is reused; a conflicting name gets a number. Nothing selects or
dispatches that prompt automatically.

## Walk

1. Open Settings and expand Connect a provider without an account.
   Both routes still work, neither contains System prompt.
2. Open an old conversation. Check Default · Locked, its history, model and
   existing prompt. No edit action can overwrite that chat.
3. In a new chat, tap the preset chip → Manage presets → Add a preset.
   Enter a name and prompt; check Cancel, save, Edit and Done. The chat
   choice remains unchanged until a row is picked.
4. Choose a custom row, then edit its library copy before sending. The draft
   keeps its saved version. Picking the updated row explicitly opts into it.
5. Send, retry a failed first provider request, change model, reopen and
   compact. The chat keeps its prompt revision. Edits and deletion do not
   affect it or its workers; a new picker reflects the library.
6. Repeat with Minimal and Default. Never contact a provider on selection,
   expose credentials, change permissions or inject per-turn preset fields.

## Cache witness

Use the same provider, model, fixed tool and messages on parent and candidate.
Compare raw loopback HTTP bodies from LegacyPresetWireWitnessTest and
PresetRevisionWireJiTTest. The latter sends before and after editing, appends
a turn to check the prefix, changes the choice in a new chat, then deletes
the row and checks both frozen versions again. This measures byte stability,
not a live cache-hit rate, spend or billed token count.

Matched against `14d56d3c`, same fixed messages, tool order, endpoint type
and model. The post-edit request for the started chat matched its original
body. A new pick used the edited text. Deleting the library row changed
neither chat's frozen body.

| Loopback fixture | Bytes | SHA-256 (parent and candidate) |
| --- | ---: | --- |
| Existing Default | 1346 | `04024f168946acced83a525fd3b9e46ec5f3c45572fd4e7ac3472ac530181fd6` |
| Existing Custom | 1333 | `9e0c11e4544d38f4ce2b6ed9f2d9b44ad88f0320be91d46078da05169814bf6e` |
| Started chat, before and after edit | 932 | `b46c47e87c068d7bf7002a2c8025021a4019bc4151f5856d9c41d450ff787d92` |
| Started chat, append a turn | 1007 | `7cf1967796c15960f61443c0091e048f35308d8711ad76dda7b642a6be1ca561` |
| New chat, edited pick | 926 | `78ebafaffecd18c597fe4b0784d475cb80f4edef7f0a80e44825b8802ddf6ae5` |

## Recheck without packaging

On a host with the project's JDK, Android SDK and NDK:

```sh
python3 -m unittest discover -s scripts -p 'test_*.py'
./gradlew testDebugUnitTest --stacktrace
./gradlew lintDebug --stacktrace
```

Use the individual checks for a code-only round. The full Android Build
workflow also assembles, stages and uploads a debug package.

# Session prompt presets

The owner screenshot shows one small chooser next to the new-chat composer
controls, not a gallery. Use Rivet’s existing neutral surfaces, **concentric-corners**,
real 48 dp touch targets and one subtle lock label. Built-in and custom entries
are separate. Only Standard, PTC, Minimal and Creator ship; none of the owner's
private names or templates ship.

| State | Expected transition | Side checks |
| --- | --- | --- |
| Old chat | Read-only Default; keep existing system prompt and provider behavior. | Existing explicit Settings Apply still works where it did before. No synthetic overlay or added provider payload. |
| Empty/new chat | Pick Default, one built-in, or a user-made template. | Default is the legacy system prompt for this chat. Show that an explicit preset replaces, not combines with, that optional prompt. No new permission, skill, provider contact or dispatch. |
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
current draft snapshot. Settings explains the conflict and does not offer
Apply to a preset chat; the model-dispatch guard also rejects that operation.

Walk: old chat → Default remains and Settings can still explicitly apply;
new chat → Default → choose Creator → read chip → send → locked; retry
the first provider error → same revision; switch model → same revision;
reopen → same revision; /compact → same prefix, legitimate history
replacement; edit/delete library row → old chat unchanged, new picks updated.
A child uses the same parent prompt identity and the normal recipient gate.
Independent route/scope permissions still win over preset selection.

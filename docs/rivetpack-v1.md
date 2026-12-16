# Local packs: format v1 and project reads

Open **Settings → Plugins → Review sample** for the [Project overview example](../app/src/main/resources/rivet-packs/project-overview.rivetpack.json).
Review shows a fictional Android project. It does not read your files.
**Cancel** keeps the current list unchanged. To try the sample, tap **Review
sample** again and scroll to **Install pack**. The **Installed** screen shows
the pack switched off. Check the project name, then tap **Enable for this
project**. Only **Try on this project** runs the local check here.

**Import local file** opens Android's document picker in local-only mode. Pick a
`*.rivetpack.json` file from device storage or Downloads. Rivet accepts the
platform storage, downloads and media document authorities, not links, ZIPs
or arbitrary document providers. Review the source, claimed publisher,
version, SHA-256 and requested reads. Cancel to keep the old copy. Choose
**Install pack** or **Replace pack** to store this exact copy without enabling
it. Replacing a pack turns it off in every project, even for identical bytes.
Open an installed entry to review it again or remove it.

## Use in a project

1. Open a chat with access to the project. In **Settings → Plugins**, open
   the installed entry, check the project name, and tap **Enable for this
   project**. This uses the existing Android folder grant, not a new grant.
   At most four packs can be active per project and one pack can have up to
   64 project activations. A replacement always starts disabled.
2. **Try on this project** returns a copyable, local JSON summary without
   contacting a model. You can try again after changing the project. A
   result is a snapshot, not an ongoing watch. You can still tap **Disable
   for this project** while the read is waiting. A late result will not appear.
3. To use a pack in the chat, type `/` and pick one qualified
   `pack-id / item-id` under Plugins. For a project read the selected tool
   is available to the coordinator only for this task. A model can choose
   not to call it. For a guide, the selected instructions go into the first
   normal request as attributed data. The selection never adds a system
   prompt or a catalogue. **Remove** on the composer clears the pending
   selection; **Remove pack** in Settings deletes it from this device.
4. For a local model use **Try on this project**, not the chat tool. Pack
   actions are unavailable to local routes, workers and chat-only attachment
   turns. A native selection cannot grant writes, command access or keys.

Disabling, removing, replacing or losing the project grant invalidates the
old selection. Re-enabling identical bytes does not restore it. An already
sent result cannot be taken back. If protected history cannot be sent under
its saved route and permissions, Rivet keeps that transcript and asks you
to choose a new chat rather than silently rewriting or resending it.

Do not put secrets in packs. A digest identifies bytes, not the publisher.
App-private storage does not protect data from another process with the
same Android identity.

## Document

One UTF-8 JSON object, at most 512 KiB including whitespace. No BOM,
comments, duplicate decoded keys, unknown fields, trailing input or trailing
commas. Supported values: objects, arrays, strings and positive decimal
integers, at most nine digits. No fractions, exponents, signs or leading
zeros. Maximum nesting: eight levels including the root and value.
Maximum 512 nodes including field names. Each decoded string is at most
64 KiB in UTF-8. Invalid Unicode, unpaired surrogates and controls other
than escaped tab, CR and LF are rejected.

| Top-level field | Rules |
| --- | --- |
| `formatVersion` | Integer `1` |
| `packId` | Two segments separated by one dot, e.g. `lab.notes`, 64 characters total at most |
| `version` | Three release numbers, e.g. `1.2.0`, one to six digits each, no leading zeros, suffixes or prefixes |
| `hostProtocol` | Object with `min: 1` and `max` from 1 to 255 |
| `label`, `publisher` | Display text, at most 64 and 80 UTF-16 units respectively |
| `description` | Optional display text, maximum 240 UTF-16 units |
| `tools`, `skills`, `resources` | Optional arrays, at most 4, 8 and 16 entries respectively. Include at least one tool or skill. |

Segments and local IDs start with a lowercase ASCII letter. Use lowercase
letters, digits and single internal hyphens. Local IDs are unique across all
three arrays and at most 40 characters. The UI shows tool IDs under their pack,
never as built-in names. Underscores and the built-in tool IDs `skill`,
`remember` and `present` are not allowed for tool IDs.

Display text must be nonblank and trimmed, without control characters,
format controls or line/paragraph separators. Text from the file is never
used as a link, path, program or HTML.

## Read declarations

A tool has `id`, `description` (display text up to 240 UTF-16 units) and
`steps` (one to four ordered objects). Each step names an exact operation,
integer `version: 1` and one fixed `input` object:

| `operation` | `input` |
| --- | --- |
| `project.listTopLevel` | `{"limit":16}` with an integer from 1 to 32 |
| `project.manifestSummary` | `{"projection":"android"}` or `{"projection":"node"}` |

No arbitrary schemas, paths, string expansion, remote lookups or operation
callbacks. For this one selected tool, the coordinator receives only
`plugin_read` with empty arguments. The host chooses the actual project
and rechecks the approved pack revision and activation before each step
and before returning a result. Each step uses an Android directory page,
not a file open. The JSON result is limited to 2 KiB.

The name projection recognizes only `app`, `src`, `lib`, `README.md`,
`build.gradle.kts`, `settings.gradle.kts` and `package.json`. A manifest
summary reports a fixed Android build marker (`build.gradle` or
`build.gradle.kts`) or Node marker (`package.json`) among the first 32
entries. “Not seen” does not mean absent. No file contents or arbitrary
path names are included.

## Skills and references

```json
{
  "formatVersion": 1,
  "packId": "lab.notes",
  "version": "1.0.0",
  "hostProtocol": {"min": 1, "max": 1},
  "label": "Notes",
  "publisher": "Example",
  "skills": [{
    "id": "plan",
    "markdown": "---\nname: plan\ndescription: Plan a release.\n---\nReview the release notes.",
    "resources": ["checklist"]
  }],
  "resources": [{"id": "checklist", "text": "Check known issues."}]
}
```

Each skill's `markdown` must pass the existing SKILL.md parser. The name
must match `id`, and the body must contain text. Frontmatter grants
nothing. Optional `resources` lists distinct IDs in this file only.
A resource has `id` and nonblank `text`. The 64 KiB limit applies to the
entire skill including frontmatter and to each reference.

Rivet keeps up to 16 packs in private no-backup storage. It stores a small
index and the original bytes together in one record, syncs the staged file
and uses one atomic rename. A stale review cannot overwrite a newer record.
Opening the list reads the short headers; opening a pack checks the selected
body and its digest. No document URI is kept. Packs do not install standalone
skills or change existing skill precedence.

Only a user-invocable pack skill appears in the picker. If it declares a
reference, the existing `skill` tool can request `resource:ID` during
that selection. It cannot read siblings or another pack. The per-body
UTF-8 ceilings, including the guide framing, are 768 bytes for windows up
to 4,096 tokens, 2,048 for windows up to 8,192 and 8,192 otherwise. A
larger selected guide is refused instead of truncated. These byte limits
are not tokenizer measurements.

Normal standalone skills keep their precedence: project `.rivet/skills`,
project `.agents/skills`, user-installed, then bundled. **Settings → Skills**
lets you preview them locally and choose their use. The two new built-in
guides, `review-diff` and `diagnose-test-failure`, are manual only. Type
`/review-diff Check this change.` or select a row and add a task. Choose
a guide after the current turn, not in a queued message. The legacy
`rivet-manual` asset remains unchanged.

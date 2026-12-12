# Local packs: v1 preview

Open **Settings → Plugins → Review sample** for the [Project overview example](../app/src/main/resources/rivet-packs/project-overview.rivetpack.json).
The example shows a fictional Android project. It never looks at your files.

**Import local file** opens Android's document picker in local-only mode. Pick a
`*.rivetpack.json` file from device storage or Downloads. Rivet accepts the
platform storage, downloads and media document authorities, not links, ZIPs
or arbitrary document providers. Review the source, claimed publisher,
version, SHA-256 and requested reads. Cancel to keep the old copy. Choose
**Install disabled** or **Replace disabled** to store this exact copy. Open an
installed entry to review it again or remove it.

This build cannot enable a pack, issue a project read, run its tools, or
supply a pack skill to a model. There is no plugin registry on the chat
path. The declared reads below describe the proposed format, not grants.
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
callbacks. The bundled illustration filters a fixed list of known example
names and build types. It neither opens nor parses a real manifest.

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

Enabling real reads requires the same native project scope, route and
revocation checks as the main agent, including a final check before sharing
read results. That integration is outside this preview.

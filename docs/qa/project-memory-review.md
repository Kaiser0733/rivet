# Project memory reviews

On the 14d56d3c parent, the memory fact forced Ask even under YOLO. After the
assistant's reply, the batch entered the ordinary five-minute approval gate.
The exact old result reproduced at virtual time 300,000 ms: “The review
expired. Nothing was sent. Request a fresh review if still needed.” No
memory write had run. Approving an old generic review still expires as before;
project memory no longer uses that gate.

| State | What the user sees | Transition and guard |
| --- | --- | --- |
| YOLO already authorized for the exact live project | No review. Quiet “Project memory / Saved.” notice after the correlated successful tool result. | Only the prepared coordinator `remember` operation and live write grant can append. Known credentials and secret-shaped strings cannot enter the notebook or queue. |
| Ask or Basic YOLO | “Project memory waiting”, the proposed note, Review / Apply / Discard; count if more than one. | Queue locally when the model proposes, in order. The provider turn finishes. Reopening and time passing do not grant, expire or send anything. |
| Examine a proposal | Full note and destination name. | Closing Review makes no change. Apply or Discard must match the exact head displayed. |
| Apply | Saved or already in memory. | Revalidate session, persisted project binding and original writable SAF grant. Verify the notebook hash before append. Other Markdown and notes remain. Later drafts against the same verified revision advance only when our append completes. |
| Discard | A local history line names the discarded note. | No read of the notebook is needed to decide; no notebook change or provider call. The next item stays queued. |
| Conflict, I/O or missing grant | Names the unsaved note and why. Retry is available. | Changed notebook must be refreshed and explicitly approved again; a stale or reissued workspace grant cannot gain approval. |
| App is interrupted at the SAF/SQLite boundary | Save not confirmed; Retry verifies first. | If the exact note is already present, acknowledge it without repeating the write. Otherwise require the captured revision and another explicit tap. |

**Never:** promote an existing Ask draft because mode switched to YOLO; grant
a different project after moving away and back; let a duplicate tap apply the
next note; overwrite user Markdown; report a queued review as saved; change
generic tool approval windows or signed-in access. Clearing/deleting a
conversation removes its drafts as part of that deliberate operation. Worker
and alarm tool exposure are not expanded.

## Verify

1. Full YOLO, writable project: `remember` adds a fact once and shows the
   quiet notice. Trigger the second identical note; the notebook is unchanged.
2. Ask and Basic YOLO: two distinct proposed notes wait independently. Return
   after six hours and after reopening the chat. Discard the first, apply the
   second, double-tap the old first action; only the second reaches the file.
3. Queue two notes against the same notebook, apply both in order; our first
   save does not make the second falsely conflict. Make an outside edit while
   a note waits; first Apply does not touch the file, refresh presents the
   latest revision, and a separate Apply adds the note without replacing text.
4. Move away/back, revoke/regrant the tree, and interrupt a write at the
   receipt boundary. An old scope never writes; a verified present fact never
   replays. Keep an ordinary pending write-file approval as the control.

The review queue and its outcome notices are not sent as prompt-prefix
instructions. The real memory append is observed later by the existing
project-memory context producer. Queueing/reviewing/discarding never contacts
a provider. Host Compose captures exercise real native Android graphics, not a
phone/OEM SAF stress claim. No packaging is needed for these checks.

---
name: rivet-manual
description: Look up how Rivet works, where to find a setting, and what its tools, approvals, or Undo can do.
---

## Chats and projects

Open the sidebar for your conversations, projects, Tools, Browser, Models, and Settings. Choose a project to open its conversation. Use the working-folder chip under the composer to see the current folder or choose another project. To move a conversation, use the change-folder action for that conversation. Other chats keep their own folders.

The project is the starting folder for file tools and commands. Use the folder permissions in Settings to grant access elsewhere. The agent can list `grants` to find the paths Rivet assigned. If Android revokes folder access, pick the folder again.

## Models and approvals

Use the model button in a chat to switch models or reasoning effort. Open Settings → Account & providers to add or edit an account.

Open Settings → Autonomy to choose a mode.

- **Ask** shows an approval before changes and commands.
- **Basic YOLO** lets routine changes proceed. Sensitive actions still ask.
- **YOLO** skips approval prompts for permitted tools. It requires confirmation when you turn it on.

`/basic-yolo` and `/yolo` toggle their mode. Repeat the active command to go back to Ask. The chat heading shows when either mode is on. A pending card stays with its conversation until you answer it or the turn ends. You can use the sidebar while it waits.

## Commands and browser

Foreground commands have a two-minute limit. Use a background process for longer jobs and open Tools to read its output or stop it. Termux runs in another app; its command can continue after Rivet stops waiting.

In Termux, omit `cwd` for this chat’s project, or use a granted folder’s `grants/<id>` path. Use the returned `workspace_path` (`$RIVET_WORKSPACE`) there and `file_tool_root` in file tools, not the sandbox’s private path. A device-storage or Termux HOME project subfolder can be shared directly; cloud folders use a bounded temporary copy. Use an absolute cwd outside the project only for intentional Termux-only work.

For an unbound chat, choose **Projects → Move this chat** and pick the existing project folder with your files. This keeps the conversation; it does not move or merge files.

Open Browser from the sidebar to read or interact with a page. Settings → Browser memory sets how much memory the browser can use. Open a sign-in page in your normal browser if the in-app browser asks you to leave it.

## Workers

Workers can handle parts of a job in parallel. Open Tools → Subagents or tap a worker's row in chat to read its result and status. Choose the available worker models in Settings. Workers start read-only. A worker with an assigned write scope can edit paths within that scope.

## Memory and Undo

Settings → Memory & compaction shows saved memory and compaction controls. Compaction shortens the context a model receives. The chat history stays available.

After a project edit, the chat can show a changed-files row with Undo. Rivet checks the current files before restoring its checkpoint so newer edits stay safe. If a checkpoint could not be recorded, Rivet says Undo is unavailable. Project checkpoints cover project files. An external delete can have its own saved copy if the tool reports that Undo is available. External writes have no Undo.

package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.parseJsonObject
import com.kaiser.rivet.runtime.TermuxCommand
import com.kaiser.rivet.workspace.WorkspaceFailure
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

internal object AgentToolError {
    // Every WorkspaceFailure.Reason already carries a complete explanation. Derive
    // the entries from the reason itself so a new reason cannot reach the model as a
    // bare code, which is what made the model retry the same edit until the runaway
    // guard fired.
    private val workspaceActions = WorkspaceFailure.Reason.entries.associate {
        it.name.lowercase() to it.message
    }
    private val actions = workspaceActions + mapOf(
        "browser_manual_only" to "Rivet Browser is controlled through the browser tools. Do not use this tool to open it.",
        "browser_backend_changed" to "The selected browser changed. This action was not sent. Do not retry.",
        "project_timeout" to "This operation timed out. Check the files or process before retrying.",
        "sync_required" to "Rivet could not safely reconcile project changes. Stop and review the project before retrying.",
        "sync_timeout" to "The project sync took too long and is still pending. Check the workspace before the next change.",
        "workspace_unavailable" to "Choose the project again before retrying the command.",
        "workspace_changed" to "The selected project changed. Start a new request in the current project.",
        "runtime_unavailable" to "Rivet could not start the command runner. Try again.",
        "shizuku_not_connected" to "Shizuku shell mode is off or not connected. Use run_command without shell_user, or ask the user to turn on Settings → Phone access → Shizuku.",
        "shizuku_wrong_identity" to "Shizuku isn't running as ADB shell (UID 2000) or root (UID 0). Start it with ADB, wireless debugging, or root.",
        "shizuku_unsupported" to "This Shizuku version is too old for shell mode. Update Shizuku and reconnect.",
        "shizuku_dead" to "Shizuku stopped before the command finished. It may have run partly or not at all; do not retry until the user reconnects Shizuku.",
        "shizuku_unresponsive" to "The Shizuku shell did not answer in time, so Rivet cancelled it. Check the current state before retrying.",
        "shizuku_shell_failed" to "The Shizuku shell failed while running this command. Check stdout and stderr for what happened before retrying.",
        "shizuku_start_failed" to "The Shizuku shell could not start this command. Check the folder and command, then retry.",
        "shizuku_cwd_unavailable" to "That folder is not available to the shell user. Use a real device-storage path, or omit cwd to use the shared storage root.",
        "shizuku_file_failed" to "Shizuku could not complete the file operation. Check the path and permissions, then retry.",
        "device_file_not_found" to "That device path does not exist. List the folder first, then retry.",
        "device_file_permission_denied" to "Shizuku's identity cannot read or change that path. Check the path and Shizuku's permissions.",
        "device_file_invalid_path" to "Use an absolute device path without '..'.",
        "device_file_protected_path" to "Rivet won't delete a storage or system root. Choose a folder inside it.",
        "device_file_exists" to "The target already exists. Set overwrite=true only when replacing it is intended.",
        "device_file_is_directory" to "That path is a folder. Use recursive=true or list it first.",
        "device_file_not_directory" to "That path is not a folder. Pass a folder path for list.",
        "device_file_io_error" to "Shizuku could not finish the file operation. Check the path and try again.",
        "device_file_too_large" to "Write at most 256 KB per call; split the content.",
        "device_file_invalid_arguments" to "Check the file arguments: action, absolute path, and matching to/content/offset.",
        "denied" to "The user denied this mutation. Do not retry it without a new request.",
        "checkpoint_unavailable" to "Rivet could not start Undo for this action while the project is over the 50,000 item or 500 MB checkpoint limit. The action still ran only if the result has no error. Add generated folders to .rivetignore to restore Undo.",
        "checkpoint_limit" to "Undo was skipped for this action because the project exceeds the 50,000 item or 500 MB checkpoint limit. The action still ran. Add generated folders to .rivetignore to restore Undo.",
        "invalid_cwd" to "This folder is outside the project. Use a project-relative folder or omit cwd.",
        "interrupted" to "Inspect workspace state before retrying; the operation outcome is unknown.",
        "outcome_unknown" to "The earlier execution may have changed state. Rivet withheld this replay. Verify the effect and ask the user before a new action.",
        "already_attempted" to "This already ran and hit an error, so Rivet won't run it again automatically. Check the current state first, then ask for a new action if it's still needed.",
        "journal_unavailable" to "Rivet could not save a receipt for this action. The action was withheld.",
        "worker_shell_scope_unavailable" to "Rivet cannot enforce this worker’s write scope for shell commands. Use scoped file tools or ask the coordinator to run the command.",
        "unsafe_entry" to "Rivet found a project item it could not safely access. Remove or rename it before retrying.",
        "unsupported_system_management" to "Rivet cannot install apps, packages, or other Android system software.",
        "approval_unavailable" to "Rivet could not safely request confirmation for this operation, so it stopped.",
        "approval_expired" to "The review expired. Nothing was sent. Request a fresh review if still needed.",
        "action_revoked" to "The turn or action is no longer active. Rivet withheld it.",
        "approval_changed" to "The target or workspace changed while approval was pending. Rivet withheld the action.",
        "process_limit" to "Rivet already has the maximum number of active project operations. Stop one in Tools and retry.",
        "output_unavailable" to "Cached command output expired or does not exist. Re-run the command with grep, tail, or max_lines.",
        "thermal_blocked" to "The phone is too hot. Wait for it to cool before retrying, and do not retry the same long command now.",
        "battery_low" to "Not started: low battery blocks background jobs and command timeouts over 60 s. Charge first.",
        "foreground_service_unavailable" to "Rivet couldn't keep the background process or local preview running. Try again while Rivet is open.",
        "preview_unavailable" to "Rivet couldn't start a local preview for this project. Check the selected files and try again.",
        "process_unavailable" to "That Rivet process is no longer active. List active processes before trying again.",
        "invalid_url" to "Rivet only downloads from valid HTTPS addresses without embedded credentials.",
        "redirect_blocked" to "Rivet stopped the download because the redirect was not allowed.",
        "download_too_large" to "This download exceeds Rivet's 64 MiB limit. Choose a smaller file.",
        "download_sha_mismatch" to "The downloaded file did not match the expected checksum. No project file was changed.",
        "destination_exists" to "That project file already exists. Read it first and provide its current hash before replacing it.",
        "download_failed" to "The server could not provide this file. Check the address and try again.",
        "network_error" to "Rivet couldn't reach the download server. Check the address and connection, then try again.",
        "invalid_checksum" to "Use a 64-character SHA-256 checksum or leave the checksum blank.",
        "capability_addon_required" to "That capability needs the separate phone add-on. See Settings → Phone access → Advanced.",
        "app_not_found" to "Android couldn't open that app. Check the package name or choose an installed app.",
        "no_app_for_file" to "Android couldn't open this file. Check the path and install an app that can open its type.",
        "share_unavailable" to "Android couldn't show the share sheet. Check the file or try sharing text from Rivet.",
        "compose_unavailable" to "Android couldn't open a draft. Choose or install an email, messaging, or calendar app.",
        "invalid_arguments" to "The tool arguments did not match this tool's JSON contract. Re-read the argument names and send one complete JSON object.",
        "tool_failed" to "The tool failed before returning a result. Check its arguments and the current state before retrying.",
        "workspace_error" to "The tool failed before completing its action. Check the project state, then retry if the action is still needed.",
        "phone_shot_denied" to "Screen capture was declined.",
        "phone_shot_cancelled" to "Screen capture was cancelled.",
        "phone_shot_timeout" to "Screen capture timed out.",
        "phone_shot_notification_missing" to "Android didn't post Rivet's capture notification. Check Screen capture notifications.",
        "phone_shot_save_failed" to "Rivet captured the screen but couldn't save the image to the project.",
        "phone_shot_needs_project" to "Choose a project folder before capturing the screen.",
        "phone_shot_unavailable" to "Rivet couldn't start screen capture on this device.",
        "phone_shot_needs_foreground" to "Rivet needs to be on screen to ask for capture permission — bring Rivet to the front and retry",
        "phone_shot_notifications_off" to "Turn on Rivet's Screen capture notifications, then try again.",
        "phone_shot_busy" to "Finish or cancel the current screen capture, then try again.",
        "termux_missing" to "Install the Termux app, then follow the setup in Settings → Phone access.",
        "termux_external_apps_off" to "Termux reported that external commands are disabled. " + TermuxCommand.SETUP,
        "termux_no_result" to "Termux sent a reply without readable command results. The command may already have run.",
        "termux_permission_required" to TermuxCommand.SETUP,
        "termux_cwd_unavailable" to "The command did not run. Check the folder path and Rivet’s project grant.",
        "termux_workspace_busy" to "A sandbox command or terminal is using this project. Wait for it to finish syncing before running Termux.",
        "termux_workspace_not_shared" to "No shared project is bound to this chat. In Projects → Move this chat, choose the existing writable project folder, or use its grants/<id> as cwd. No command ran or files moved.",
        "termux_project_subfolder_required" to "Select the existing project subfolder, not all of HOME or shared storage. Use Projects → Move this chat. No files were moved.",
        "termux_workspace_alias_mismatch" to "Could not verify this folder as safe to use. For project work, omit cwd or use its relative path or grants/<id>. If the folder was moved or is a shortcut, select the actual project folder. The Termux command did not run.",
        "termux_workspace_permission" to "Termux couldn't read and write this project. For shared device storage, run termux-setup-storage in Termux and allow storage access. The command did not run.",
        "termux_workspace_read_only" to "The command did not run. Grant Rivet write access to this project folder or choose another folder.",
        "termux_copy_not_started" to "The command did not run. See detail or choose a smaller directly shared folder.",
        "termux_copy_unconfirmed" to "No changes were copied back. The command may have run; inspect the Termux copy before retrying.",
        "termux_copy_pending" to "Copy-back stopped. Some changes may already be saved; compare the project with recovery_path. Do not rerun the command.",
        "termux_copy_retained" to "Project changes were verified. The private copy could not be removed; inspect recovery_path.",
        "termux_workspace_unconfirmed" to "The command may have run, but Rivet could not confirm its files in the shared folder. Check the project before retrying.",
        "termux_unavailable" to "Rivet couldn't start the Termux service. Open Termux once, then try again while Rivet is open.",
        "termux_timeout" to "Rivet stopped waiting. The command may still be running in Termux.",
        "command_timeout" to "The foreground command timed out.",
        "termux_output_missing" to "Check workspace access and read the saved Termux output at output_path.",
        "termux_nonzero_exit" to "Check exit_code, stdout and stderr before retrying.",
        "termux_command_failed" to "Termux reported an error. Check the returned details before retrying.",
        "grant_missing" to "Choose a folder in Settings → Phone access, then use its exact grants/ path.",
        "grant_alias_ambiguous" to "More than one granted folder has that displayed path. Use the exact grants/ path.",
        "listing_unavailable" to "Rivet could not list this folder. Its contents are unknown.",
        "grant_revoked" to "Grant revoked — re-grant in Settings → Phone access.",
        "grant_read_only" to "This grant is read-only. Choose a folder that allows write access in Settings → Phone access.",
        "inbox_read_only" to "The inbox is read-only. Create a separate copy if you need to edit the contents.",
        "inbox_search_unavailable" to "Use list_directory and read_file to inspect the inbox.",
        "cross_folder_move" to "Move files within the same project or granted folder.",
        "file_project_unavailable" to "Choose a project or use a grants/ or inbox/ path.",
        "invalid_offset" to "Read the file from a different offset. This one is past the end or splits a character.",
        "output_limit" to "Ask for a smaller part of this file. The requested range is too large for one result.",
        "outside_file_scope" to "That path is outside this worker's write_scope. Only edit paths declared in your write_scope.",
        "worker_read_only" to "This subagent is read-only: no write scope was declared, so Rivet refused the write without asking.",
        "owned_by_worker" to "Await that worker or ask the user to stop it before editing its files.",
        "page_modal_blocked" to "Call browser_reset(reopen=true) to clear the blocking JavaScript dialog, then retry.",
        "browser_eval_timeout" to "The JS expression timed out. Simplify it or call browser_reset(reopen=true) if the page is hung.",
        "browser_eval_exception" to "Fix the JS expression or inspect page errors with browser_console.",
        "browser_origin_mismatch" to "Open the expected same-origin page with browser_open before evaluating.",
        "browser_js_disabled" to "Enable JavaScript in browser settings or use browser_read instead.",
        "browser_sensitive_field" to "Use the page in your browser and type the password/OTP/card yourself.",
        "browser_tool_timeout" to "Check browser_status or browser_read before retrying. A click or submit may already have happened.",
        "browser_wait_probe_failed" to "Check browser_status or browser_read. If JavaScript is disabled, wait for an exact URL instead.",
        "browser_wait_timeout" to "Inspect current state with browser_status, browser_console, or browser_read before retrying.",
        "browser_renderer_unavailable" to "Try opening the page again or use browser_open with mode=reader for public text.",
        "renderer_unresponsive" to "The browser engine is unresponsive and one automatic recovery already failed. Do not retry this browser call. Continue without the browser or tell the user Rivet Browser needs a restart.",
        "page_slow" to "The page script took too long to respond because the page is busy or slow. Try a simpler expression, wait briefly, or read the page instead.",
        "browser_renderer_lost" to "Open the page again before waiting on it.",
        "browser_renderer_died" to "The renderer stopped. Inspect the page in a fresh browser call before repeating any action.",
        "browser_target" to "Check the selector or use browser_read refs before retrying.",
        "browser_renderer_blocked" to "Close an unused app, then reopen the page. Use reader mode for public text.",
        "browser_renderer_oom" to "Free memory before reopening the page; do not clear storage or repeat a submission.",
        "browser_cleartext_blocked" to "Use https:// for public pages, or pass preview_root/preview_entry (or http://127.0.0.1:PORT/) for local files.",
        "browser_loopback_unreachable" to "Start the preview with preview_root/preview_entry or start_preview, or start a server with spawn_process.",
        "browser_load_failed" to "Check the URL, network, or server process, then retry browser_open.",
        "browser_companion_missing" to "Install the matching Rivet Browser app first, then retry.",
        "browser_companion_mismatch" to "Use matching release builds of Rivet and Rivet Browser.",
        "browser_companion_update" to "Update Rivet Browser to a build that supports agent tools.",
        "browser_companion_unsupported" to "Rivet Browser needs Android 9 or later.",
        "browser_companion_start_blocked" to "Turn off battery restrictions for Rivet Browser in Android Settings, then retry.",
        "browser_companion_timeout" to "Rivet Browser didn't finish starting. Keep Rivet on screen, then check browser_status before retrying.",
        "browser_companion_not_running" to "Rivet Browser is installed but not running. The next browser action starts it.",
        "browser_companion_offline" to "Rivet starts Rivet Browser's service on the next browser action. Check browser_status before retrying.",
        "browser_not_open" to "Open a page with browser_open before using browser tools.",
        "browser_empty" to "Wait for the page to finish loading, then retry browser_read.",
        "browser_chunk_out_of_range" to "Read chunk 0 first, then use a returned chunk index.",
        "browser_page_loading" to "Wait for the page to finish loading, then retry browser_read.",
        "browser_screenshot_blocked" to "Use browser_read/browser_find in this memory tier, or open the page in the phone's browser.",
        "browser_teardown_pending" to "Wait for the browser to finish closing, then retry.",
        "browser_timeout" to "Check the server/process and retry browser_open, or call browser_reset(reopen=true).",
        "browser_network" to "Check the URL, server process, and connection, then retry.",
        "browser_http" to "Check preview_entry/server routes or retry browser_open; a 4xx/5xx page may still be readable.",
        "browser_too_large" to "Use a smaller page or open it in the phone's browser.",
        "browser_redirect" to "Use the final page URL or check the server redirects.",
    )
    fun content(code: String, statusCode: Int? = null, subject: String? = null): String {
        val baseCode = if (code.startsWith("owned_by_worker:")) "owned_by_worker" else code
        val workerJob = if (code.startsWith("owned_by_worker:")) {
            code.removePrefix("owned_by_worker:").takeIf { it.isNotEmpty() }
        } else null
        return buildJsonObject {
            put("error", baseCode)
            workerJob?.let { put("worker", it) }
            actions[baseCode]?.let { put("required_action", it) }
            statusCode?.let { put("status_code", it) }
            // The path that blocked the call, when the failure has one.
            subject?.let { put("path", it) }
        }.toString()
    }

    fun action(code: String): String? =
        actions[if (code.startsWith("owned_by_worker:")) "owned_by_worker" else code]

    fun withExpectedArguments(
        result: AgentToolResult,
        error: JsonObject,
        tool: AgentToolDefinition?,
    ): AgentToolResult {
        val schema = tool?.parameters ?: return result
        val required = schema["required"] as? JsonArray ?: emptyList()
        val properties = schema["properties"] as? JsonObject
        val shape = required.mapNotNull { argument ->
            val name = (argument as? JsonPrimitive)?.content ?: return@mapNotNull null
            val type = (properties?.get(name) as? JsonObject)?.get("type")
            val label = when (type) {
                is JsonPrimitive -> type.content
                is JsonArray -> type.filterIsInstance<JsonPrimitive>().joinToString(" or ") { it.content }
                else -> "value"
            }
            "$name ($label)"
        }.joinToString()
        val expected = if (shape.isNotEmpty()) "Required arguments: $shape."
        else when (val hint = tool?.name?.let(::oneOfHint)) {
            null -> if (properties.isNullOrEmpty()) "No arguments are required."
            else "Accepted arguments: ${properties.keys.joinToString()}."
            else -> "Provide one of: $hint."
        }
        val action = (error["required_action"] as? JsonPrimitive)?.content ?: actions.getValue("invalid_arguments")
        return result.copy(content = JsonObject(error + ("required_action" to JsonPrimitive("$action $expected"))).toString())
    }

    // These tools accept different argument sets for different modes, so an empty
    // required list does not mean the tool works with no arguments.
    private val oneOf = mapOf(
        "run_command" to "command or output_id",
        "browser_click" to "selector or text",
        "browser_wait_for" to "selector, text, url, or js",
    )

    private fun oneOfHint(tool: String): String? = oneOf[tool]

    fun details(result: AgentToolResult): JsonObject? = if (result.error) parseJsonObject(result.content) else null
}

package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.CHECKPOINT_TIMEOUT_MS
import com.kaiser.rivet.runtime.projectDeadline
import com.kaiser.rivet.runtime.TurnRunContext
import com.kaiser.rivet.runtime.TermuxCommand
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

private val projectTools = setOf(
    "run_command", "termux_command", "start_preview", "spawn_process",
    "write_file", "apply_patch", "create_file", "create_directory", "rename_path", "move_path",
    "delete_path", "read_file", "list_directory", "search_files", "git_status", "git_diff",
    "download_file", "remember",
)

internal suspend fun <T> AgentToolCall.withProjectDeadline(execution: Boolean = false, work: suspend () -> T): T {
    if (name !in projectTools || currentCoroutineContext()[TurnRunContext] == null) return work()
    val millis = if (execution && (name == "run_command" || name == "termux_command")) {
        val requested = runCatching {
            Json.parseToJsonElement(arguments).jsonObject["timeout_ms"]?.jsonPrimitive?.longOrNull
        }.getOrNull()
        val command = name == "run_command"
        val default = TermuxCommand.DEFAULT_TIMEOUT_MS.toLong()
        val maximum = if (command) default else 600_000L
        (requested ?: default).coerceIn(1L, maximum) + 5_000L
    } else if (execution) 30_000L else 5_000L
    return projectDeadline(millis, work)
}

internal suspend fun <T> AgentToolCall.withCheckpointDeadline(work: suspend () -> T): T =
    if (name in projectTools && currentCoroutineContext()[TurnRunContext] != null) {
        projectDeadline(CHECKPOINT_TIMEOUT_MS, work)
    } else work()

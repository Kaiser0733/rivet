package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.CHECKPOINT_TIMEOUT_MS
import com.kaiser.rivet.runtime.COMMAND_PREPARE_TIMEOUT_MS
import com.kaiser.rivet.runtime.checkpointDeadline
import com.kaiser.rivet.runtime.projectDeadline
import com.kaiser.rivet.runtime.TurnRunContext
import kotlin.coroutines.CoroutineContext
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

internal object CommandWorktreeBudget : CoroutineContext.Element, CoroutineContext.Key<CommandWorktreeBudget> {
    override val key: CoroutineContext.Key<*> get() = this
}

internal suspend fun <T> AgentToolCall.withProjectDeadline(
    execution: AgentToolEffect? = null,
    work: suspend () -> T,
): T {
    if (execution == AgentToolEffect.ForegroundCommand) {
        val requested = runCatching {
            Json.parseToJsonElement(arguments).jsonObject["timeout_ms"]?.jsonPrimitive?.longOrNull
        }.getOrNull()?.takeIf { it > 0 }
        val prepare = if (name == "run_command" && currentCoroutineContext()[CommandWorktreeBudget] != null) {
            COMMAND_PREPARE_TIMEOUT_MS
        } else 0L
        return projectDeadline(prepare + foregroundCommandTimeout(requested), work)
    }
    if (name !in projectTools || currentCoroutineContext()[TurnRunContext] == null) return work()
    return projectDeadline(if (execution == null) 5_000L else 30_000L, work)
}

internal suspend fun <T> AgentToolCall.withCheckpointDeadline(work: suspend () -> T): T =
    if (name in projectTools && currentCoroutineContext()[TurnRunContext] != null) {
        checkpointDeadline(CHECKPOINT_TIMEOUT_MS, work)
    } else work()

package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserWaitLimits
import com.kaiser.rivet.runtime.CHECKPOINT_TIMEOUT_MS
import com.kaiser.rivet.runtime.checkpointDeadline
import com.kaiser.rivet.runtime.projectDeadline
import com.kaiser.rivet.runtime.TurnRunContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// These tools inspect the live target before deciding whether the user must approve it.
private val browserTargetChecks = setOf("browser_click", "browser_key", "browser_tap", "browser_upload")

private const val TERMUX_TIMEOUT_GRACE_MS = 20_000L

private val projectTools = setOf(
    "run_command", "termux_command", "start_preview", "spawn_process",
    "write_file", "apply_patch", "create_file", "create_directory", "rename_path", "move_path",
    "delete_path", "read_file", "list_directory", "search_files", "git_status", "git_diff",
    "download_file",
)

internal object CommandWorktreeBudget : CoroutineContext.Element, CoroutineContext.Key<CommandWorktreeBudget> {
    override val key: CoroutineContext.Key<*> get() = this
}

internal class BrowserToolDeadline(
    call: AgentToolCall,
    preparing: Boolean,
    millis: Long,
) : Exception("Browser tool timed out") {
    private val wait = !preparing && call.name == "browser_wait_for"
    private val code = if (wait) "browser_wait_timeout" else "browser_tool_timeout"
    val result = AgentToolResult(call.id, call.name, buildJsonObject {
        put("error", code)
        put("stage", if (preparing) "prepare" else "execute")
        put("timeout_ms", millis)
        put("detail", when {
            preparing -> "The browser did not finish preparing this action in ${millis}ms."
            wait -> "The wait ended after ${millis}ms, including time in the browser queue."
            else -> "The browser did not finish this action in ${millis}ms."
        })
        if (wait) {
            put("matched", false)
            put("timed_out", true)
        }
        put("required_action", AgentToolError.action(code))
    }.toString(), error = true, summary = "Timed out  ${call.name}")
}

private fun AgentToolCall.requestedTimeout(): Long? = runCatching {
    Json.parseToJsonElement(arguments).jsonObject["timeout_ms"]?.jsonPrimitive?.longOrNull
}.getOrNull()

internal suspend fun <T> AgentToolCall.withProjectDeadline(
    execution: AgentToolEffect? = null,
    work: suspend () -> T,
): T {
    if (name.startsWith("browser_")) {
        val millis = when {
            execution == null && name !in browserTargetChecks -> 5_000L
            name == "browser_wait_for" -> requestedTimeout()
                ?.takeIf { it in BrowserWaitLimits.MIN_MS.toLong()..BrowserWaitLimits.MAX_MS.toLong() }
                ?: BrowserWaitLimits.DEFAULT_MS.toLong()
            else -> 45_000L
        }
        // The queued lease and WebView callbacks must be cancelled with this call, not left on an IO job.
        return (withTimeoutOrNull(millis) { Result.success(work()) }
            ?: throw BrowserToolDeadline(this, execution == null, millis)).getOrThrow()
    }
    if (execution == AgentToolEffect.ForegroundCommand) {
        val requested = requestedTimeout()?.takeIf { it > 0 }
        if (name == "run_command" && currentCoroutineContext()[CommandWorktreeBudget] != null) return work()
        val millis = when (name) {
            "run_command" -> builtinCommandTimeout(requested)
            // Give TermuxBridge its own timeout and kill dispatch before the outer
            // deadline cancels it, scaled so short test/command waits stay short.
            "termux_command" -> foregroundCommandTimeout(requested) +
                minOf(TERMUX_TIMEOUT_GRACE_MS, foregroundCommandTimeout(requested))
            else -> foregroundCommandTimeout(requested)
        }
        return projectDeadline(millis, work)
    }
    if (name !in projectTools || currentCoroutineContext()[TurnRunContext] == null) return work()
    return projectDeadline(if (execution == null) 5_000L else 30_000L, work)
}

internal suspend fun <T> AgentToolCall.withCheckpointDeadline(work: suspend () -> T): T =
    if (name in projectTools && currentCoroutineContext()[TurnRunContext] != null) {
        checkpointDeadline(CHECKPOINT_TIMEOUT_MS, work)
    } else work()

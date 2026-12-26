package com.kaiser.rivet.agent

import com.kaiser.rivet.alarm.AlarmTool
import com.kaiser.rivet.subagent.WorkerRecord
import java.util.IdentityHashMap
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

enum class ActivityOutcome { Queued, WaitingApproval, Running, Completed, Failed, Denied, Blocked, Cancelled, Unknown }

data class AgentActivityOperation(
    val id: String,
    val title: String,
    val detail: String,
    val outcome: ActivityOutcome,
    val outcomeDetail: String? = null,
    val toolName: String = "",
    val workerId: String? = null,
    val approvalExpired: Boolean = false,
)

data class AgentActivityGroup(
    val id: String,
    val summary: String,
    val operations: List<AgentActivityOperation>,
)

sealed interface AgentConversationItem {
    data class Message(val message: AgentMessage) : AgentConversationItem
    data class Activity(val group: AgentActivityGroup) : AgentConversationItem
    data class SystemNotice(val text: String, val goalCreated: GoalCreated? = null) : AgentConversationItem
}

/** One visible transcript window. Message instances are immutable, but a later receipt can finish a call. */
class AgentActivityProjection {
    private var rows = IdentityHashMap<AgentMessage, Row>()

    internal fun forEachItem(
        messages: List<AgentMessage>,
        liveEvents: List<AgentToolLifecycle>,
        workers: List<WorkerRecord>,
        emit: (Int, AgentConversationItem) -> Unit,
    ) {
        val live = liveEvents.associateBy { it.correlationKey }
        val workersById = workers.associateBy { it.id }
        val spawnDetails = mutableMapOf<String, String>()
        val visible = IdentityHashMap<AgentMessage, Row>()
        messages.forEachIndexed { index, message ->
            if (message.role == AgentRole.Tool ||
                message.internalContext != null && message.role != AgentRole.Context) return@forEachIndexed
            val row = rows[message] ?: Row(message)
            visible[message] = row
            row.item?.let { emit(index, it) }
            row.batch?.let { emit(index, it.project(messages, index, live, workersById, spawnDetails)) }
        }
        rows = visible
    }

    // Reuse the same receipt correlation and completion classifier as the chat timeline.
    // No live lifecycle cue or success in an earlier turn can attest to this wake.
    internal fun hasSavedToolCompletion(messages: List<AgentMessage>, after: Int): Boolean =
        (after + 1 until messages.size).any { index ->
            val message = messages[index]
            message.role == AgentRole.Assistant && message.toolCalls.isNotEmpty() &&
                messages.receiptsForCallsAt(index).values.any { result ->
                    val value = objectValue(result.content)
                    value["status"].primitiveContent() !in setOf("already_done", "waiting_for_review", "proposed") &&
                        resultOutcome(result, value) == ActivityOutcome.Completed
                }
        }

    private inner class Row(message: AgentMessage) {
        val batch = if (message.role == AgentRole.Assistant && message.toolCalls.isNotEmpty())
            message.toolCalls.filterNot { AlarmTool.handles(it.name) }.takeIf { it.isNotEmpty() }?.let(::CallBatch)
        else null
        val item = when (message.role) {
            AgentRole.User -> AgentConversationItem.Message(message)
            AgentRole.Assistant -> if (message.text.isNotBlank() || message.reasoning != null || message.interrupted)
                AgentConversationItem.Message(AgentMessage.assistant(message.text,
                    reasoning = message.reasoning, interrupted = message.interrupted)) else null
            AgentRole.Tool -> null
            AgentRole.Context -> message.validatedContext()?.let { context ->
                when {
                    context.kind == com.kaiser.rivet.alarm.ALARM_CONTEXT -> AgentConversationItem.Message(message)
                    CompactionNotice.isNotice(context.kind) ->
                        AgentConversationItem.SystemNotice(CompactionNotice.display(context.content),
                            message.goalCreated.takeIf { context.kind == CompactionNotice.COMMAND_KIND })
                    else -> null
                }
            }
        }
    }

    private inner class CallBatch(private val calls: List<AgentToolCall>) {
        private val keys = calls.map { AgentToolLifecycle.keyFor(it.id) }
        private val groupId = AgentToolLifecycle.groupKeyFor(calls.asSequence().map { it.id })
        private val hasWorkers = calls.any { it.name == "spawn_subagent" || it.name == "await_subagents" }
        private val callArgs = calls.map { objectValue(it.arguments) }
        private val parsedResults = java.util.IdentityHashMap<AgentToolResult, Map<String, kotlinx.serialization.json.JsonElement>>()
        private val detailResults = arrayOfNulls<AgentToolResult>(calls.size)
        private val details = arrayOfNulls<String>(calls.size)
        private var receiptRows = emptyList<AgentMessage>()
        private var allReceiptsFound = false
        private var stages = emptyList<AgentToolLifecycleStage?>()
        private var workerInputs = emptyList<WorkerInput>()
        private var spawns = emptyMap<String, String>()
        private var last: AgentConversationItem.Activity? = null

        fun project(
            messages: List<AgentMessage>, index: Int, live: Map<String, AgentToolLifecycle>,
            workers: Map<String, WorkerRecord>, spawnDetails: MutableMap<String, String>,
        ): AgentConversationItem.Activity {
            val cached = last
            if (cached != null && sameReceiptRun(messages, index + 1) &&
                keys.indices.all { stages[it] == live[keys[it]]?.stage } &&
                workerInputs.all { it.matches(workers[it.id], spawnDetails[it.id]) }) {
                spawnDetails.putAll(spawns)
                return cached
            }

            val earlierSpawns = if (hasWorkers) spawnDetails.toMap() else emptyMap()
            val receipts = messages.receiptsForCallsAt(index)
            val ops = calls.flatMapIndexed { i, call ->
                val result = receipts[call.id]
                val args = callArgs[i]
                val value = valueOf(result)
                operations(call, keys[i], result, args, value,
                    baseDetail(i, call, result, args, value), live[keys[i]], workers, spawnDetails)
            }
            allReceiptsFound = calls.all { it.id in receipts }
            // Never keep a subList: it would retain the old transcript after paging.
            receiptRows = buildList {
                for (i in index + 1 until messages.size) {
                    val row = messages[i]
                    if (row.endsReceiptRun()) break
                    add(row)
                }
            }
            stages = keys.map { live[it]?.stage }
            if (hasWorkers) {
                workerInputs = ops.mapNotNull { it.workerId }.distinct().map { id ->
                    WorkerInput(id, workers[id]?.job, workers[id]?.modelLabel, earlierSpawns[id])
                }
                spawns = buildMap {
                    for (op in ops) if (op.toolName == "spawn_subagent" && op.workerId != null) put(op.workerId, op.detail)
                }
            }
            return AgentConversationItem.Activity(AgentActivityGroup(groupId, summarize(ops), ops)).also { last = it }
        }

        private fun valueOf(result: AgentToolResult?): Map<String, kotlinx.serialization.json.JsonElement> =
            if (result == null) emptyMap() else parsedResults.getOrPut(result) { objectValue(result.content) }

        private fun baseDetail(
            index: Int,
            call: AgentToolCall,
            result: AgentToolResult?,
            args: Map<String, kotlinx.serialization.json.JsonElement>,
            value: Map<String, kotlinx.serialization.json.JsonElement>,
        ): String {
            if (call.name == "spawn_subagent" || call.name == "await_subagents") return detail(call.name, args, value)
            if (detailResults[index] === result && details[index] != null) return details[index]!!
            return detail(call.name, args, value).also {
                detailResults[index] = result
                details[index] = it
            }
        }

        private fun sameReceiptRun(messages: List<AgentMessage>, start: Int): Boolean {
            if (messages.size - start < receiptRows.size ||
                receiptRows.indices.any { receiptRows[it] !== messages[start + it] }) return false
            // receiptsForCallsAt takes the first match. Rows after a complete batch can't change it.
            val next = messages.getOrNull(start + receiptRows.size)
            return allReceiptsFound || next == null || next.endsReceiptRun()
        }

        private fun AgentMessage.endsReceiptRun() =
            internalContext == null && role != AgentRole.Tool && role != AgentRole.Context
    }

    private data class WorkerInput(val id: String, val job: String?, val model: String?, val spawn: String?) {
        fun matches(worker: WorkerRecord?, previousSpawn: String?) =
            job == worker?.job && model == worker?.modelLabel && spawn == previousSpawn
    }

    private fun operations(
        call: AgentToolCall,
        key: String,
        result: AgentToolResult?,
        args: Map<String, kotlinx.serialization.json.JsonElement>,
        value: Map<String, kotlinx.serialization.json.JsonElement>,
        baseDetail: String,
        live: AgentToolLifecycle?,
        workers: Map<String, WorkerRecord>,
        spawnDetails: MutableMap<String, String>,
    ): List<AgentActivityOperation> {
        val outcome = result?.let { resultOutcome(it, value) } ?: when {
            // Completion telemetry can precede the durable correlated receipt.
            call.name == "download_file" && live?.stage == AgentToolLifecycleStage.Completed -> ActivityOutcome.Running
            else -> live?.stage?.let(::liveOutcome) ?: ActivityOutcome.Unknown
        }
        val exit = value["exit_code"].primitiveContent()?.toIntOrNull()
        val error = value["error"].primitiveContent()
        val outcomeDetail = when {
            call.name == "run_command" && exit != null && exit != 0 &&
                value["runtime_observation"].primitiveContent() == RuntimeDiagnostics.SSL_LOADER ->
                "Exit $exit · stderr reports Python _ssl load failure"
            (call.name == "run_command" || call.name == "termux_command") && exit != null -> "Exit $exit"
            outcome in setOf(ActivityOutcome.Failed, ActivityOutcome.Blocked) && error != null ->
                value["reason"].primitiveContent() ?: value["required_action"].primitiveContent()
                    ?: AgentToolError.action(error) ?: error
            live?.stage == AgentToolLifecycleStage.AwaitingApproval -> "Waiting for approval"
            outcome == ActivityOutcome.Unknown && error != null ->
                AgentToolError.action(error) ?: "Outcome unknown"
            result == null && live == null -> "Outcome unknown"
            else -> null
        }
        // Correlation keys are hashes — the projection never carries raw call ids.
        val base = AgentActivityOperation(
            id = key,
            title = title(call.name),
            detail = baseDetail,
            outcome = outcome,
            outcomeDetail = outcomeDetail,
            toolName = call.name,
            approvalExpired = error == "approval_expired",
        )
        val workerId = value["worker_id"].primitiveContent()?.takeIf(String::isNotBlank)
        if (call.name == "spawn_subagent") {
            val worker = workerId?.let(workers::get)
            val detail = workerDetail(args["job"].primitiveContent() ?: worker?.job,
                value["model_label"].primitiveContent() ?: worker?.modelLabel ?: args["model"].primitiveContent())
            if (workerId != null) spawnDetails[workerId] = detail
            return listOf(base.copy(detail = detail, workerId = workerId))
        }
        if (call.name != "await_subagents") return listOf(base)

        val ids = (listOfNotNull(workerId) +
            (value["workers"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonObject)?.get("worker_id").primitiveContent()
            } + workerIds(value["timed_out"]) + workerIds(value["running"]) + workerIds(value["worker_ids"]) +
            workerIds(args["ids"] ?: args["worker_ids"])).filter(String::isNotBlank).distinct()
        return ids.map { id ->
            val worker = workers[id]
            val detail = worker?.let { workerDetail(it.job, it.modelLabel) } ?: spawnDetails[id].orEmpty()
            base.copy(id = "${base.id}:$id", detail = detail, workerId = id)
        }.ifEmpty { listOf(base) }
    }

    private fun workerIds(value: JsonElement?) =
        (value as? JsonArray).orEmpty().mapNotNull { it.primitiveContent() }

    private fun workerDetail(job: String?, model: String?) =
        listOfNotNull(job, model).filter(String::isNotBlank).joinToString("\n") {
            it.lineSequence().joinToString(" ")
        }

    private fun resultOutcome(result: AgentToolResult, value: Map<String, kotlinx.serialization.json.JsonElement>): ActivityOutcome {
        val error = value["error"].primitiveContent()
        if (result.error || error != null) return when (error) {
            "denied" -> ActivityOutcome.Denied
            "cancelled" -> ActivityOutcome.Cancelled
            "interrupted", "outcome_unknown" -> ActivityOutcome.Unknown
            "not_executed", "no_progress", "session_limit", "runaway_guard", "workspace_unavailable",
            "workspace_changed", "approval_changed", "approval_expired", "action_revoked",
            "journal_unavailable", "sync_required", "runtime_unavailable", "checkpoint_unavailable",
            "unsafe_entry", "process_limit", "foreground_service_unavailable", "preview_unavailable",
            "battery_low", "thermal_blocked" ->
                ActivityOutcome.Blocked
            else -> ActivityOutcome.Failed
        }
        if (result.name == "download_file") {
            // An error payload is authoritative even if a stored envelope lacks
            // its error flag. Past tense also requires the download receipt.
            val size = value["size"].primitiveContent()?.toLongOrNull()
            if (value["path"].primitiveContent().isNullOrBlank() || size == null || size < 0 ||
                value["sha256"].primitiveContent()?.matches(SHA256) != true) {
                return ActivityOutcome.Unknown
            }
        }
        if (result.name == "run_command" || result.name == "termux_command") {
            val exit = value["exit_code"].primitiveContent()?.toIntOrNull()
            val sync = value["sync"].primitiveContent()
            // Background hand-off and cached output have their own receipts.
            // An empty or damaged envelope alone is not evidence of execution.
            if (exit == null && value["process_id"].primitiveContent().isNullOrBlank() &&
                value["output_id"].primitiveContent().isNullOrBlank()) return ActivityOutcome.Unknown
            if (exit != null && exit != 0 || sync in setOf("conflict", "failed", "interrupted", "pending")) {
                return ActivityOutcome.Failed
            }
        }
        return ActivityOutcome.Completed
    }

    private fun liveOutcome(stage: AgentToolLifecycleStage) = when (stage) {
        AgentToolLifecycleStage.Queued -> ActivityOutcome.Queued
        AgentToolLifecycleStage.AwaitingApproval -> ActivityOutcome.WaitingApproval
        AgentToolLifecycleStage.Started -> ActivityOutcome.Running
        AgentToolLifecycleStage.Completed -> ActivityOutcome.Completed
        AgentToolLifecycleStage.Failed -> ActivityOutcome.Failed
        AgentToolLifecycleStage.Denied -> ActivityOutcome.Denied
        AgentToolLifecycleStage.Blocked -> ActivityOutcome.Blocked
        AgentToolLifecycleStage.Cancelled -> ActivityOutcome.Cancelled
    }

    private fun detail(
        name: String,
        args: Map<String, kotlinx.serialization.json.JsonElement>,
        result: Map<String, kotlinx.serialization.json.JsonElement>,
    ): String {
        fun arg(key: String) = args[key].primitiveContent()
        fun output(key: String) = result[key].primitiveContent()
        val path = output("path") ?: arg("path")
        val text = when (name) {
            "read_file", "list_directory", "write_file", "apply_patch", "create_file", "create_directory",
            "delete_path", "download_file" -> path ?: ""
            "search_files" -> arg("query")?.let { "\"$it\"${path?.let { p -> " in $p" }.orEmpty()}" }.orEmpty()
            "git_status" -> "Git status"
            "git_diff" -> path?.takeIf(String::isNotEmpty) ?: "Project changes"
            "rename_path" -> "${arg("path").orEmpty()} → ${output("path") ?: arg("new_name").orEmpty()}"
            "move_path" -> "${arg("path").orEmpty()} → ${output("path") ?: arg("destination").orEmpty()}"
            "run_command", "termux_command", "spawn_process" -> arg("command").orEmpty()
            "process_output" -> arg("process_id").orEmpty()
            "start_preview" -> output("entry") ?: arg("entry").orEmpty()
            "list_processes" -> result["processes"]?.let { "${runCatching { it.jsonArray.size }.getOrDefault(0)} active" }.orEmpty()
            "browser_upload" -> output("origin").orEmpty()
            "browser_open" -> arg("url") ?: arg("preview_entry") ?: ""
            "browser_eval" -> arg("expression").orEmpty()
            "browser_key" -> arg("key").orEmpty()
            "browser_wait_for" -> listOfNotNull(
                arg("selector")?.let { "selector:$it" },
                arg("text")?.let { "text:\"$it\"" },
                if (arg("network_idle") == "true") "network_idle" else null,
            ).joinToString(" + ")
            "browser_console", "browser_status", "browser_reset",
            "browser_read", "browser_find" -> ""
            else -> ""
        }
        return safeText(text, if (name == "run_command") MAX_COMMAND_DISPLAY_CHARS else MAX_DETAIL_CHARS)
    }

    private fun title(name: String): String = when (name) {
        "spawn_subagent" -> "Start worker"
        "await_subagents" -> "Await worker"
        "present" -> "Present files"
        "read_file" -> "Read"
        "list_directory" -> "List"
        "search_files" -> "Search"
        "git_status", "git_diff" -> "Inspect Git"
        "write_file", "apply_patch" -> "Edit"
        "create_file", "create_directory" -> "Create"
        "rename_path" -> "Rename"
        "move_path" -> "Move"
        "delete_path" -> "Delete"
        "run_command", "termux_command" -> "Run"
        "spawn_process" -> "Start background process"
        "process_output" -> "Read process output"
        "download_file" -> "Download"
        "start_preview" -> "Preview"
        "list_processes" -> "List processes"
        "stop_process" -> "Stop process"
        "browser_open", "browser_read", "browser_find", "browser_click",
        "browser_type", "browser_scroll", "browser_back", "browser_shot",
        "browser_close", "browser_tap", "browser_swipe" -> "Browser"
        "browser_upload" -> "Offer files"
        "browser_eval" -> "Evaluate browser JS"
        "browser_console" -> "Read browser console"
        "browser_key" -> "Press browser key"
        "browser_wait_for" -> "Wait for browser"
        "browser_reset" -> "Reset browser"
        "browser_status" -> "Browser status"
        else -> "Project operation"
    }

    private fun summarize(operations: List<AgentActivityOperation>): String {
        val counts = linkedMapOf<Pair<String, ActivityOutcome>, Int>()
        operations.forEach { operation ->
            val key = operation.title to operation.outcome
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts.map { (key, count) ->
            val (title, outcome) = key
            val (verb, unit) = when (title) {
                "Read" -> "Read" to "file"
                "List" -> "Listed" to "folder"
                "Search" -> "Searched" to "search"
                "Inspect Git" -> "Inspected Git" to "operation"
                "Edit" -> "Edited" to "file"
                "Create" -> "Created" to "item"
                "Delete" -> "Deleted" to "item"
                "Rename" -> "Renamed" to "item"
                "Move" -> "Moved" to "item"
                "Run" -> "Ran" to "command"
                "Start background process" -> "Started" to "background process"
                "Read process output" -> "Read" to "process output"
                "Download" -> "Downloaded" to "file"
                "Preview" -> "Started" to "preview"
                "List processes" -> "Listed" to "process list"
                "Stop process" -> "Stopped" to "process"
                "Browser" -> "Used" to "browser action"
                "Evaluate browser JS" -> "Evaluated" to "browser expression"
                "Read browser console" -> "Read" to "browser console"
                "Press browser key" -> "Pressed" to "browser key"
                "Wait for browser" -> "Waited for" to "browser condition"
                "Reset browser" -> "Reset" to "browser renderer"
                "Browser status" -> "Checked" to "browser status"
                else -> "Handled" to "operation"
            }
            val plural = if (count == 1) unit else when (unit) {
                "file" -> "files"
                "folder" -> "folders"
                "search" -> "searches"
                "operation" -> "operations"
                "command" -> "commands"
                "item" -> "items"
                "preview" -> "previews"
                "process list" -> "process lists"
                "process" -> "processes"
                "browser action" -> "browser actions"
                "browser expression" -> "browser expressions"
                "browser console" -> "browser consoles"
                "browser key" -> "browser keys"
                "browser condition" -> "browser conditions"
                "browser renderer" -> "browser renderers"
                "browser status" -> "browser statuses"
                else -> "operations"
            }
            if (outcome == ActivityOutcome.Completed) "$verb $count $plural"
            else "$title $count $plural (${outcome.label()})"
        }.joinToString(" · ")
    }

    private fun ActivityOutcome.label() = when (this) {
        ActivityOutcome.Queued -> "Queued"
        ActivityOutcome.WaitingApproval -> "Waiting for approval"
        ActivityOutcome.Running -> "Running"
        ActivityOutcome.Completed -> "Completed"
        ActivityOutcome.Failed -> "Failed"
        ActivityOutcome.Denied -> "Denied"
        ActivityOutcome.Blocked -> "Stopped"
        ActivityOutcome.Cancelled -> "Cancelled"
        ActivityOutcome.Unknown -> "Outcome unknown"
    }

    private fun objectValue(value: String): Map<String, kotlinx.serialization.json.JsonElement> = try {
        json.parseToJsonElement(value).jsonObject
    } catch (_: SerializationException) { emptyMap() }
    catch (_: IllegalArgumentException) { emptyMap() }

    private fun JsonElement?.primitiveContent(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun safeText(value: String, limit: Int): String {
        if (value.isEmpty()) return ""
        var sanitized = value
            .replace(SECRET_ASSIGNMENT, "$1$2[redacted]")
            .replace(BEARER, "Bearer [redacted]")
            .replace(URL_USERINFO, "$1[redacted]@")
            .replace(USER_FLAG, "$1[redacted]")
            .replace(SHORT_USER_FLAG, " -u$1[redacted]")
            .replace(SK_KEY, "[redacted]")
        if (sanitized.any { it.isISOControl() }) {
            sanitized = buildString(sanitized.length) {
                for (char in sanitized) append(if (char.isISOControl()) ' ' else char)
            }
        }
        return sanitized.trim().take(limit).dropLastWhile { it.isHighSurrogate() }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private const val MAX_DETAIL_CHARS = 180
        private const val MAX_COMMAND_DISPLAY_CHARS = 260
        private val SHA256 = Regex("[0-9a-fA-F]{64}")
        private val SECRET_ASSIGNMENT = Regex("(?i)(api[_-]?key|token|password|secret)(\\s*[:=]\\s*)[^\\s]+")
        private val BEARER = Regex("(?i)bearer\\s+[^\\s]+")
        private val URL_USERINFO = Regex("(?i)(https?://)[^/@\\s]+@")
        private val USER_FLAG = Regex("(?i)(?:--user(?:name)?|--password)(\\s+)[^\\s]+")
        private val SHORT_USER_FLAG = Regex("(?i)(?:^|\\s)-u(\\s+)[^\\s]+")
        private val SK_KEY = Regex("\\bsk-[A-Za-z0-9_-]{12,}")

        fun conversation(
            messages: List<AgentMessage>,
            liveEvents: List<AgentToolLifecycle> = emptyList(),
            workers: List<WorkerRecord> = emptyList(),
        ): List<AgentConversationItem> = buildList {
            AgentActivityProjection().forEachItem(messages, liveEvents, workers) { _, item -> add(item) }
        }
    }
}

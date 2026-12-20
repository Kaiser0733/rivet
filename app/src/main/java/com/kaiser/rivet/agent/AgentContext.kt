package com.kaiser.rivet.agent

import com.kaiser.rivet.subagent.ResultEnvelope
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class ContextPlan(
    val retained: List<AgentMessage>,
    val summaryInput: String,
    val originalBytes: Int,
    val retainedBytes: Int,
    val removed: List<AgentMessage> = emptyList(),
)

/** Plans a smaller active transcript without changing the durable event history. */
internal object AgentContext {
    private const val SUMMARY_INPUT_BYTES = 96 * 1024
    private const val TOOL_RESULT_PRUNE_THRESHOLD = 8192
    private const val TOOL_RESULT_HEAD = 4096
    private const val TOOL_RESULT_TAIL = 1024
    private const val TOOL_RESULT_PRUNE_MARKER = "\n[Tool result middle omitted.]\n"
    private const val WORKER_RESULT_TOOL = "await_subagents"
    private const val ARGUMENT_EXCERPT_CHARS = 600
    private val ARGUMENT_EXCERPT_TOOLS = setOf("write_file", "create_file", "apply_patch")
    private val serializer = ListSerializer(AgentMessage.serializer())
    private val secretPattern = Regex("(?i)(sk-[a-z0-9_-]{12,}|gh[pousr]_[a-z0-9]{20,}|AIza[a-z0-9_-]{20,}|AKIA[A-Z0-9]{16})")
    private val bearerPattern = Regex("(?i)\\bBearer\\s+[a-z0-9._~+/-]{12,}")
    private val assignedSecretPattern = Regex("(?i)\\b(?:api[_-]?key|access[_-]?token|password|secret)\\s*[:=]\\s*['\"]?[a-z0-9._~+/-]{12,}")
    private val privateKeyPattern = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----",
        RegexOption.DOT_MATCHES_ALL)

    fun serializedBytes(messages: List<AgentMessage>): Int =
        Json.encodeToString(serializer, messages).toByteArray(Charsets.UTF_8).size

    /** Drops whole reasoning traces oldest-first, always keeping the newest thought. */
    fun dropOldestReasoning(
        messages: List<AgentMessage>,
        minimumSavingsBytes: Int = 1,
    ): List<AgentMessage>? {
        require(minimumSavingsBytes >= 0)
        val newest = messages.indexOfLast { it.role == AgentRole.Assistant && it.reasoning != null }
        if (newest < 0 || messages.none { it.role == AgentRole.Assistant && it.reasoning != null && it !== messages[newest] }) {
            return null
        }
        val original = serializedBytes(messages)
        val result = messages.toMutableList()
        for (index in result.indices) {
            if (index == newest) continue
            val message = result[index]
            if (message.role != AgentRole.Assistant || message.reasoning == null) continue
            result[index] = message.copy(reasoning = null)
            if (original - serializedBytes(result) >= minimumSavingsBytes) return result
        }
        return result.takeIf { serializedBytes(it) < original }
    }

    // Keep the ordinary wire append-only. A compaction is already a new cache
    // prefix, so expire old log pages here, even in the otherwise protected tail.
    fun archiveObservations(messages: List<AgentMessage>): List<AgentMessage> {
        val completed = messages.indexOfLast {
            it.isHumanUserTurn || it.role == AgentRole.Assistant && it.toolCalls.isEmpty() && !it.interrupted
        }
        var changed: MutableList<AgentMessage>? = null
        val redundant = mutableSetOf<Int>()
        for (i in 1 until completed) {
            val row = messages[i]
            if (row.role != AgentRole.Tool) continue
            if (i + 2 < completed && identicalPoll(messages, i)) {
                redundant += i - 1
                redundant += i
                continue
            }
            val calls = messages[i - 1].toolCalls
            val results = row.toolResults.mapIndexed { index, result ->
                val call = calls.getOrNull(index)
                if (call == null || !isRunLog(call, result)) result else {
                    val receipt = prunedContent(call, result)
                    if (receipt.toByteArray().size < result.content.toByteArray().size)
                        result.copy(content = receipt) else result
                }
            }
            if (results != row.toolResults) {
                if (changed == null) changed = messages.toMutableList()
                changed[i] = row.copy(toolResults = results)
            }
        }
        val result = changed ?: messages
        return if (redundant.isEmpty()) result else result.filterIndexed { i, _ -> i !in redundant }
    }

    // Only adjacent identical read-only polls. Do not touch signed, parallel,
    // failed, interrupted, or text-bearing exchanges; always keep the last pair.
    private fun identicalPoll(rows: List<AgentMessage>, i: Int): Boolean {
        val call = rows[i - 1].toolCalls.singleOrNull() ?: return false
        if (call.name != "process_output" && call.name != "browser_read") return false
        val receipt = rows[i].toolResults.singleOrNull() ?: return false
        if (receipt.error || receipt.callId != call.id || receipt.name != call.name ||
            rows[i - 1] != AgentMessage.assistant("", listOf(call)) ||
            rows[i] != AgentMessage.tools(listOf(receipt))) return false
        val next = rows[i + 1].toolCalls.singleOrNull() ?: return false
        return call.copy(id = next.id) == next &&
            rows[i + 1] == AgentMessage.assistant("", listOf(next)) &&
            rows[i + 2] == AgentMessage.tools(listOf(receipt.copy(callId = next.id)))
    }

    private val logView = Regex("""(?:cat|tail|head)\s+(?:-[\w-]+\s+|\d+\s+)*(?:[\w./-]*/)?RUNLOG\.md""",
        RegexOption.IGNORE_CASE)

    private fun isRunLog(call: AgentToolCall, result: AgentToolResult): Boolean {
        if (result.error || call.id != result.callId || call.name != result.name ||
            !call.arguments.contains("RUNLOG", ignoreCase = true)) return false
        val args = parseObject(call.arguments) ?: return false
        return when (call.name) {
            "read_file" -> (args["path"] as? JsonPrimitive)?.content?.substringAfterLast('/')
                .equals("RUNLOG.md", ignoreCase = true)
            "run_command" -> (args["command"] as? JsonPrimitive)?.content?.trim()?.matches(logView) == true &&
                runCommandCanPrune(result)
            else -> false
        }
    }

    fun pruneOldResults(
        messages: List<AgentMessage>,
        protectedTailBytes: Int,
        minimumSavingsBytes: Int = 4096,
        protectLatestToolGroup: Boolean = true,
    ): List<AgentMessage>? {
        require(protectedTailBytes >= 0)
        require(minimumSavingsBytes >= 0)
        val groups = completeGroups(messages) ?: return null
        if (groups.size < 2) return null
        val sizes = groups.map { serializedBytes(it) - 2 }
        val protected = mutableSetOf<Int>()
        if (protectLatestToolGroup || groups.last().size != 2) {
            protected += groups.lastIndex
        }
        val latestUser = groups.indexOfLast { it.singleOrNull()?.role == AgentRole.User }
        if (latestUser >= 0) protected += latestUser
        var tailBytes = if (groups.lastIndex in protected) sizes.last() else 0
        for (index in groups.lastIndex - 1 downTo 0) {
            if (tailBytes + sizes[index] > protectedTailBytes) break
            protected += index
            tailBytes += sizes[index]
        }
        val projected = groups.flatMapIndexed { index, group ->
            if (index in protected || group.size != 2) group else pruneToolGroup(group)
        }
        return projected.takeIf {
            it != messages && serializedBytes(messages) - serializedBytes(it) >= minimumSavingsBytes
        }
    }

    fun canStubAggressively(messages: List<AgentMessage>): Boolean {
        val userTurns = messages.count { it.role == AgentRole.User }
        if (userTurns <= 20) return true
        // A result's summary defaults to the tool name, so a blank check would call every
        // result summarised and the turn count above would guard nothing. Only a summary
        // someone actually wrote, or structured output, shows stubbing keeps its meaning.
        return messages.any { message ->
            message.toolCalls.any { it.arguments.toByteArray(Charsets.UTF_8).size >= 2048 } ||
                message.toolResults.any { result ->
                    (result.summary.isNotBlank() && result.summary != result.name) ||
                        parseObject(result.content) != null
                }
        }
    }

    private fun pruneToolGroup(group: List<AgentMessage>): List<AgentMessage> {
        val assistant = group[0]
        val tool = group[1]
        val prunedCalls = assistant.toolCalls.zip(tool.toolResults).map { (call, result) ->
            if (result.error || call.arguments.toByteArray(Charsets.UTF_8).size < 2048 ||
                call.name == "run_command" && !runCommandCanPrune(result)) call
            else call.copy(arguments = prunedArguments(call))
        }
        val prunedResults = assistant.toolCalls.zip(tool.toolResults).map { (call, result) ->
            if (!result.error && result.name == WORKER_RESULT_TOOL) {
                val content = if (result.content.toByteArray(Charsets.UTF_8).size > ResultEnvelope.MAX_PUSH_BYTES)
                    ResultEnvelope.compactAwaitResult(result.content) ?: prunedContent(call, result) else result.content
                result.copy(content = content)
            } else if (result.error || result.content.toByteArray(Charsets.UTF_8).size < 2048 ||
                result.name == "run_command" && !runCommandCanPrune(result)) result
            else result.copy(
                content = prunedContent(call, result),
                imagePath = null,
                imageMime = null,
            )
        }
        return listOf(
            if (prunedCalls == assistant.toolCalls) assistant else assistant.copy(toolCalls = prunedCalls),
            if (prunedResults == tool.toolResults) tool else tool.copy(toolResults = prunedResults),
        )
    }

    private fun prunedArguments(call: AgentToolCall): String {
        val old = parseObject(call.arguments)
        return buildJsonObject {
            put("arguments_pruned", true)
            put("arguments_notice", "Original arguments withheld; metadata only, not a replayable call.")
            put("original_bytes", call.arguments.toByteArray(Charsets.UTF_8).size)
            for (key in listOf("path", "destination", "cwd", "expected_sha256", "create_parents",
                    "overwrite", "offset", "limit", "query", "glob",
                    "output_id", "tail", "grep", "max_lines")) {
                val value = old?.get(key) as? JsonPrimitive ?: continue
                if (value.isString) put(key, clipped(value.content, 200)) else put(key, value)
            }
        }.toString()
    }

    private fun prunedContent(call: AgentToolCall, result: AgentToolResult): String {
        val old = try { Json.parseToJsonElement(result.content).jsonObject }
            catch (_: IllegalArgumentException) { null }
        return buildJsonObject {
            put("output_pruned", true)
            ToolPayload.notice(call, old).forEach { (key, value) -> put(key, value) }
            put("original_bytes", result.content.toByteArray(Charsets.UTF_8).size)
            put("summary", clipped(result.summary, 180))
            for (key in listOf("path", "sha256", "size", "exit_code", "timed_out", "sync", "worktree_vcs", "sync_path",
                    "stdout_truncated", "stderr_truncated", "stderr_present", "total_lines",
                    "returned_lines", "next_offset", "matched_lines", "output_id", "fetch", "fetch_offset",
                    "limited", "files_scanned", "entries_visited",
                    "bytes_scanned", "eof", "truncated")) {
                val value = old?.get(key) as? JsonPrimitive ?: continue
                if (value.isString) put(key, clipped(value.content, 200)) else put(key, value)
            }
        }.toString()
    }

    fun plan(
        messages: List<AgentMessage>,
        targetBytes: Int,
        minimumSavingsBytes: Int = 4096,
        sourceForSummary: List<AgentMessage> = messages,
    ): ContextPlan? {
        require(targetBytes > 0)
        require(minimumSavingsBytes >= 0)
        val originalBytes = serializedBytes(messages)
        if (originalBytes <= targetBytes) return null
        val groups = completeGroups(messages)?.filter { it.singleOrNull()?.role != AgentRole.Context } ?: return null
        if (groups.size < 2) return null
        val contextBytes = serializedBytes(ProjectContext.projection(messages, emptyList(), "")) - 2
        val sizes = groups.map { serializedBytes(it) - 2 }
        val latestUser = groups.indexOfLast { it.singleOrNull()?.role == AgentRole.User }
        var first = groups.lastIndex
        var tailBytes = 2 + contextBytes + sizes[first]
        while (first > 0 && tailBytes + sizes[first - 1] + 1 <= targetBytes) {
            first--
            tailBytes += sizes[first] + 1
        }
        fun selectedIndices(): Set<Int> = (first..groups.lastIndex).toSet() +
            if (latestUser >= 0) setOf(latestUser) else emptySet()
        var selected = selectedIndices()
        var retained = selected.sorted().flatMap(groups::get)
        while (serializedBytes(ProjectContext.projection(messages, retained, "")) > targetBytes && first < groups.lastIndex) {
            first++
            selected = selectedIndices()
            retained = selected.sorted().flatMap(groups::get)
        }
        val retainedBytes = serializedBytes(ProjectContext.projection(messages, retained, ""))
        if (retainedBytes > targetBytes || originalBytes - retainedBytes < minimumSavingsBytes) return null
        // Stubbing can change bodies, but it keeps group order and membership.
        val originalGroups = if (sourceForSummary === messages) groups else
            completeGroups(sourceForSummary)?.filter { it.singleOrNull()?.role != AgentRole.Context } ?: return null
        val removed = groups.indices.filterNot { it in selected }.flatMap(originalGroups::get)
        if (removed.isEmpty()) return null
        return ContextPlan(retained, summarizeInput(removed, SUMMARY_INPUT_BYTES), originalBytes, retainedBytes, removed)
    }

    fun planRequest(
        messages: List<AgentMessage>,
        original: List<AgentMessage>,
        keepNewest: Boolean,
        fits: (List<AgentMessage>) -> Boolean,
    ): ContextPlan? {
        fun eligible(events: List<AgentMessage>) =
            completeGroups(events)?.filter { it.singleOrNull()?.role != AgentRole.Context }
        val groups = eligible(messages) ?: return null
        val sourceGroups = eligible(original) ?: return null
        if (groups.isEmpty() || groups.size != sourceGroups.size) return null
        val latestUser = groups.indexOfLast { it.singleOrNull()?.role == AgentRole.User }
        fun retained(first: Int) = groups.indices.filter { it >= first || it == latestUser }
        var lower = 1
        var upper = if (keepNewest) groups.lastIndex else groups.size
        var boundary: Int? = null
        while (lower <= upper) {
            val middle = (lower + upper) / 2
            if (fits(retained(middle).flatMap(groups::get))) {
                boundary = middle
                upper = middle - 1
            } else lower = middle + 1
        }
        val firstKept = boundary ?: return null
        val kept = retained(firstKept)
        val removed = (0 until firstKept).filterNot { it == latestUser }.flatMap(sourceGroups::get)
        if (removed.isEmpty()) return null
        val tail = kept.flatMap(groups::get)
        return ContextPlan(tail, "", serializedBytes(messages), serializedBytes(tail), removed)
    }

    fun minimumProjection(messages: List<AgentMessage>, keepNewest: Boolean = true,
                          pruneNewest: Boolean = true): List<AgentMessage>? {
        val groups = completeGroups(messages)?.filter { it.singleOrNull()?.role != AgentRole.Context } ?: return null
        if (groups.isEmpty()) return ProjectContext.projection(messages, emptyList())
        val newest = groups.lastIndex
        val latestUser = groups.indexOfLast { it.singleOrNull()?.role == AgentRole.User }
        val retained = (setOfNotNull(latestUser.takeIf { it >= 0 }, newest.takeIf { keepNewest }).sorted()).flatMap { index ->
            val group = groups[index]
            if (pruneNewest && group.size == 2) pruneToolGroup(group) else group
        }
        return ProjectContext.projection(messages, retained)
    }

    private fun completeGroups(messages: List<AgentMessage>): List<List<AgentMessage>>? {
        val groups = mutableListOf<List<AgentMessage>>()
        var index = 0
        while (index < messages.size) {
            val message = messages[index]
            if (message.role == AgentRole.Tool) return null
            if (message.role == AgentRole.Context && (message.toolCalls.isNotEmpty() || message.toolResults.isNotEmpty() ||
                    message.text.isNotEmpty() || message.transportState != null || message.imagePaths.isNotEmpty())) return null
            if (message.role == AgentRole.Assistant && message.toolCalls.isNotEmpty()) {
                val result = messages.getOrNull(index + 1)?.takeIf { it.role == AgentRole.Tool } ?: return null
                if (message.toolCalls.any { it.id.isBlank() } ||
                    message.toolCalls.map { it.id }.toSet().size != message.toolCalls.size) return null
                if (message.toolCalls.map { it.id } != result.toolResults.map { it.callId }) return null
                groups += listOf(message, result)
                index += 2
            } else {
                groups += listOf(message)
                index++
            }
        }
        return groups
    }

    fun validGroups(messages: List<AgentMessage>): Boolean = completeGroups(messages) != null

    data class SummaryInput(val chunks: List<String>, val abbreviated: Boolean = false)

    /** Keep full switch-down chunks. A deep manual cut gets a single helper budget. */
    fun summaryChunks(messages: List<AgentMessage>, maxBytes: Int, singlePass: Boolean = false,
                      redactions: Collection<String> = emptyList()): SummaryInput {
        require(maxBytes > 0)
        val groups = completeGroups(messages)
            ?: throw IllegalArgumentException("summary_input_limit")
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var used = 0
        var abbreviated = false
        fun flush() {
            if (current.isNotEmpty()) {
                chunks += current.toString()
                current.setLength(0)
                used = 0
            }
        }
        for (group in groups) {
            var row: String? = null
            var bytes = 0
            for ((detailLimit, includeToolBody) in listOf(1200 to true, 1200 to false, 600 to false,
                    240 to false, 80 to false, 24 to false, 0 to false)) {
                val candidate = summarizeGroup(group, detailLimit, includeToolBody, redactions)
                bytes = candidate.toByteArray(Charsets.UTF_8).size
                if (bytes in 1..maxBytes) {
                    if (singlePass && (!includeToolBody || group.any { message ->
                            message.text.length > detailLimit ||
                                message.toolCalls.any { call ->
                                    val excerpt = toolArgumentExcerpt(call, Int.MAX_VALUE, redactions)
                                    excerpt != null && excerpt.length > minOf(ARGUMENT_EXCERPT_CHARS, detailLimit)
                                } ||
                                message.toolResults.any { it.content.length > TOOL_RESULT_PRUNE_THRESHOLD }
                        })) abbreviated = true
                    row = candidate
                    break
                }
            }
            if (singlePass && (row == null || used + bytes > maxBytes)) {
                return SummaryInput(listOf(digest(groups, maxBytes, redactions)), abbreviated = true)
            }
            if (row == null) throw IllegalArgumentException("summary_input_limit")
            if (used + bytes > maxBytes) flush()
            current.append(row)
            used += bytes
        }
        flush()
        return SummaryInput(chunks, abbreviated)
    }

    /** Reserve whole call/result records first. Share the rest across the conversation,
     * rather than filling the entire helper with a few old tool bodies. */
    private fun digest(groups: List<List<AgentMessage>>, maxBytes: Int, redactions: Collection<String>): String {
        val header = "[Abbreviated events. Removed messages and tool results are in the archive; search_archive searches them.]\n"
        val gap = "[Additional complete groups omitted.]\n"
        val budget = maxBytes - header.length - gap.length
        require(budget > 0)
        val tools = groups.map { group ->
            if (group.size == 2) summarizeGroup(group, 160, false, redactions, digest = true) else null
        }
        var room = budget - tools.sumOf { it?.toByteArray()?.size ?: 0 }
        var remaining = tools.count { it == null }
        val rows = groups.mapIndexed { i, group ->
            tools[i] ?: run {
                val limit = maxOf(48, room / remaining--)
                val message = group.single()
                val role = if (message.role == AgentRole.User) "USER: " else "ASSISTANT: "
                val text = redact(message.text)
                val allowance = limit - role.length - 1
                val preview = if (text.toByteArray().size <= allowance) text else {
                    // Include conclusions as well as openings, without splitting a Unicode scalar.
                    val end = text.takeLast(allowance).dropWhile { it.isLowSurrogate() }
                    val tail = InternalContext.clampUtf8(end.reversed(), allowance / 3).reversed()
                    InternalContext.clampUtf8(text, allowance, " [...] " + tail)
                }
                "$role$preview\n".also { room -= it.toByteArray().size }
            }
        }
        if (room >= 0) return header + rows.joinToString("")
        // Pathological event counts or very large parallel tool groups: never split a pair,
        // fabricate coverage or silently take only the end of the transcript.
        fun edge(sequence: Sequence<String>): List<String> {
            var left = budget / 2
            return sequence.takeWhile { left -= it.toByteArray().size; left >= 0 }.toList()
        }
        val first = edge(rows.asSequence())
        val last = edge(rows.asReversed().asSequence())
        require(first.isNotEmpty() || last.isNotEmpty())
        return header + first.joinToString("") + gap + last.asReversed().joinToString("")
    }

    fun summarizeInput(messages: List<AgentMessage>, maxBytes: Int = SUMMARY_INPUT_BYTES): String {
        require(maxBytes > 0)
        val groups = completeGroups(messages)
            ?: throw IllegalArgumentException("summary_input_limit")
        if (groups.isEmpty()) return ""

        val selected = mutableListOf<String>()
        var firstSelected = groups.size
        for (index in groups.lastIndex downTo 0) {
            val marker = if (index > 0) omittedMarker(maxBytes) ?: break else ""
            var row: String? = null
            for ((detailLimit, includeToolBody) in listOf(1200 to true, 1200 to false, 600 to false,
                    240 to false, 80 to false, 24 to false, 0 to false)) {
                val candidateRow = summarizeGroup(groups[index], detailLimit, includeToolBody)
                val candidate = marker + candidateRow + selected.joinToString("")
                if (candidateRow.isNotEmpty() && candidate.toByteArray(Charsets.UTF_8).size <= maxBytes) {
                    row = candidateRow
                    break
                }
            }
            if (row == null) break
            selected.add(0, row)
            firstSelected = index
        }

        val marker = if (firstSelected == 0) ""
            else omittedMarker(maxBytes) ?: throw IllegalArgumentException("summary_input_limit")
        val result = marker + selected.joinToString("")
        if (result.toByteArray(Charsets.UTF_8).size > maxBytes) {
            throw IllegalArgumentException("summary_input_limit")
        }
        return result
    }

    private fun summarizeGroup(group: List<AgentMessage>, detailLimit: Int, includeToolBody: Boolean,
                               redactions: Collection<String> = emptyList(), digest: Boolean = false): String = buildString {
        for (message in group) {
            when (message.role) {
                AgentRole.Context -> append("INTERNAL CONTEXT: ").append(clipped(message.internalContext?.scope.orEmpty(), 160)).append('\n')
                AgentRole.User -> if (detailLimit > 0) {
                    append("USER: ").append(clipped(message.text, detailLimit)).append('\n')
                }
                AgentRole.Assistant -> {
                    if (message.text.isNotBlank()) {
                        if (detailLimit > 0) append("ASSISTANT: ").append(clipped(message.text, detailLimit)).append('\n')
                    } else if (message.toolCalls.isEmpty()) {
                        append("ASSISTANT: [empty response]\n")
                    }
                    message.toolCalls.forEach { call ->
                        append("TOOL CALL: ").append(clipped(SecretRedactor.redact(call.name, redactions), 160))
                        toolTarget(call, detailLimit, redactions)?.let { append(' ').append(it) }
                        toolArgumentExcerpt(call, minOf(ARGUMENT_EXCERPT_CHARS, detailLimit), redactions)
                            ?.let { append(' ').append(it) }
                        append('\n')
                    }
                }
                AgentRole.Tool -> message.toolResults.forEach { result ->
                    append("TOOL RESULT: ").append(clipped(SecretRedactor.redact(result.name, redactions), 160)).append(' ')
                    val call = group.first().toolCalls.firstOrNull { it.id == result.callId }
                    if (call != null && isRunLog(call, result)) {
                        append("Historical log withheld; read the file again if needed.\n")
                        return@forEach
                    }
                    if (result.name == "run_command") {
                        append(commandSummary(result, redactions))
                        if (ToolPayload.prunedBody(result.content) != null) append(" [content withheld]")
                    } else if (ToolPayload.prunedBody(result.content) != null) append("content withheld; receipt only")
                    else append(if (result.error) "error " else "ok ")
                        .append(clipped(result.summary, minOf(180, detailLimit)))
                    if (includeToolBody) {
                        append('\n').append(prePruneToolResult(redact(result.content)))
                    } else if (result.content.isNotEmpty()) {
                        if (digest && (result.error || result.summary == result.name && result.name != "run_command")) {
                            append(' ').append(clipped(result.content, 100))
                        }
                        append(if (digest) " [excerpt]" else " [body omitted for input budget]")
                    }
                    append('\n')
                }
            }
        }
    }

    private fun prePruneToolResult(body: String): String {
        if (body.length <= TOOL_RESULT_PRUNE_THRESHOLD) return body
        val head = body.take(TOOL_RESULT_HEAD).dropLastWhile { it.isHighSurrogate() }
        val tail = body.takeLast(TOOL_RESULT_TAIL).dropWhile { it.isLowSurrogate() }
        return head + TOOL_RESULT_PRUNE_MARKER + tail
    }

    private fun omittedMarker(maxBytes: Int): String? {
        val markers = listOf(
            "[Earlier removed events omitted; archived messages and tool results are searchable with search_archive.]\n",
            "[Earlier removed events omitted.]\n",
            "[older omitted]\n",
        )
        return markers.firstOrNull { it.toByteArray(Charsets.UTF_8).size <= maxBytes }
    }

    private fun commandSummary(result: AgentToolResult, redactions: Collection<String>): String {
        val value = parseObject(result.content)
        val exitCode = (value?.get("exit_code") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val timedOut = (value?.get("timed_out") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val sync = (value?.get("sync") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val stdoutTruncated = (value?.get("stdout_truncated") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val stderrTruncated = (value?.get("stderr_truncated") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val healthy = !result.error && value != null && "error" !in value && "sync_path" !in value &&
            exitCode == 0 && timedOut == false && sync in setOf("ok", "no_changes") &&
            stdoutTruncated != null && stderrTruncated != null
        val failed = result.error || exitCode?.let { it != 0 } == true || timedOut == true
        return buildString {
            append(when { healthy -> "ok"; failed -> "failed"; else -> "unresolved" })
            if (value == null) append(" status=malformed")
            append(" exit_code=").append(exitCode ?: "unknown")
            append(" timed_out=").append(timedOut ?: "unknown")
            append(" sync=").append(sync?.let { clipped(SecretRedactor.redact(it, redactions), 40) } ?: "unknown")
            append(" stdout_truncated=").append(stdoutTruncated ?: "unknown")
            append(" stderr_truncated=").append(stderrTruncated ?: "unknown")
            (value?.get("sync_path") as? JsonPrimitive)?.content?.let {
                append(" sync_path=").append(clipped(SecretRedactor.redact(it, redactions), 120))
            }
        }
    }

    private fun runCommandCanPrune(result: AgentToolResult): Boolean {
        if (result.error) return false
        val value = parseObject(result.content) ?: return false
        val exitCode = (value["exit_code"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val timedOut = (value["timed_out"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val sync = (value["sync"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val stdoutTruncated = (value["stdout_truncated"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val stderrTruncated = (value["stderr_truncated"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        return "error" !in value && "sync_path" !in value && exitCode == 0 && timedOut == false &&
            sync in setOf("ok", "no_changes") && stdoutTruncated != null && stderrTruncated != null
    }

    private fun parseObject(content: String) = try {
        Json.parseToJsonElement(content).jsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun toolTarget(call: AgentToolCall, maxChars: Int, redactions: Collection<String>): String? {
        val fields = try { Json.parseToJsonElement(call.arguments).jsonObject }
            catch (_: IllegalArgumentException) { return null }
        val path = listOf("path", "cwd", "destination").firstNotNullOfOrNull { key ->
            (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
        // Mask the decoded target before clipping can split a registered value.
        if (path != null) return clipped(SecretRedactor.redact(path, redactions), maxChars)
        return null
    }

    private fun toolArgumentExcerpt(call: AgentToolCall, maxChars: Int,
                                    redactions: Collection<String>): String? {
        if (maxChars <= 0 || call.name !in ARGUMENT_EXCERPT_TOOLS) return null
        val fields = try { Json.parseToJsonElement(call.arguments).jsonObject }
            catch (_: IllegalArgumentException) { return null }
        val text = when (call.name) {
            "write_file", "create_file" ->
                (fields["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { "content:\n$it" }
            "apply_patch" -> (fields["edits"] as? JsonArray)?.mapNotNull { edit ->
                val item = edit as? JsonObject ?: return@mapNotNull null
                val old = (item["old_text"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val new = (item["new_text"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                "patch:\n$old\n->\n$new"
            }?.joinToString("\n---\n")
            else -> null
        } ?: return null
        return clipped(SecretRedactor.redact(text, redactions), maxChars)
    }

    private fun clipped(value: String, length: Int): String {
        if (length <= 0) return ""
        val safe = redact(value)
        return safe.take(length).dropLastWhile { it.isHighSurrogate() } +
            if (safe.length > length) " [truncated]" else ""
    }

    fun redact(value: String): String = value.replace(privateKeyPattern, "[redacted private key]")
        .replace(bearerPattern, "Bearer [redacted]")
        .replace(assignedSecretPattern, "[redacted credential]")
        .replace(secretPattern, "[redacted]")
}

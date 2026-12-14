package com.kaiser.rivet.agent

// A provider may start numbering at zero on every response. IDs are local to
// the assistant batch, not keys across a session, other chats, or providers.
internal fun canonicalToolRows(
    rows: List<AgentMessage>,
    from: Int = 0,
    allowPending: Boolean = true,
    recoverMissing: ((List<AgentMessage>) -> AgentMessage?)? = null,
): List<AgentMessage> {
    var changed: MutableList<AgentMessage>? = null
    var index = from
    fun beforeChange(): MutableList<AgentMessage> = changed ?: rows.subList(0, index)
        .toMutableList().also { changed = it }
    while (index < rows.size) {
        val assistant = rows[index]
        if (assistant.role == AgentRole.Tool) {
            // No open batch: a late callback cannot supply a second receipt.
            beforeChange()
            index++
            continue
        }
        val calls = assistant.toolCalls
        if (calls.isEmpty()) {
            changed?.add(assistant)
            index++
            continue
        }
        require(assistant.role == AgentRole.Assistant && assistant.internalContext == null)
        val ids = HashSet<String>()
        require(calls.all { it.id.isNotBlank() && ids.add(it.id) }) { "Ambiguous tool call" }
        if (allowPending && index == rows.lastIndex) {
            changed?.add(assistant)
            break
        }
        val first = rows.getOrNull(index + 1)
        if (first?.role == AgentRole.Tool && first.internalContext == null &&
            calls.size == first.toolResults.size && calls.indices.all { i ->
                val result = first.toolResults[i]
                calls[i].id == result.callId && calls[i].name == result.name
            }) {
            changed?.add(assistant)
            changed?.add(first)
            index += 2
            continue
        }

        val byId = calls.associateBy { it.id }
        val results = mutableMapOf<String, AgentToolResult>()
        var end = index + 1
        while (end < rows.size && rows[end].role == AgentRole.Tool) {
            val row = rows[end++]
            if (row.internalContext != null) continue
            for (result in row.toolResults) {
                if (byId[result.callId]?.name == result.name) results.putIfAbsent(result.callId, result)
            }
        }
        if (results.size != calls.size) {
            val recovered = recoverMissing?.invoke(rows.subList(0, index + 1))
            requireNotNull(recovered) { "Pending tool call requires its correlated results" }
            for (result in recovered.toolResults) results.putIfAbsent(result.callId, result)
        }
        beforeChange().apply {
            add(assistant)
            add(AgentMessage.tools(calls.map { results.getValue(it.id) }))
        }
        index = end
    }
    return changed ?: rows
}

internal fun canonicalAppend(
    rows: List<AgentMessage>, count: Int, last: AgentMessage?,
): List<AgentMessage> {
    // The committed prefix is canonical already. Only reopen its pending batch.
    val from = when {
        count == 0 || rows.getOrNull(count - 1) != last -> 0
        last?.toolCalls?.isNotEmpty() == true -> count - 1
        else -> count
    }
    return canonicalToolRows(rows, from)
}

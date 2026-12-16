package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.canonicalToolRows
import com.kaiser.rivet.agent.modelMessages
import kotlinx.serialization.json.JsonObject

// Reused provider IDs must remain separate exchanges. Allocate aliases in
// encounter order: an append must never change bytes in an earlier request.
internal fun wireMessages(messages: List<AgentMessage>): List<AgentMessage> {
    val rows = try {
        canonicalToolRows(modelMessages(messages), allowPending = false)
    } catch (_: IllegalArgumentException) {
        throw ProviderError.InvalidResponse("Unpaired tool history")
    }
    val used = HashSet<String>()
    var next = 1
    var changed: MutableList<AgentMessage>? = null
    for ((i, row) in rows.withIndex()) {
        if (row.toolCalls.isEmpty()) continue
        val repeated = row.toolCalls.filterNot { used.add(it.id) }
        if (repeated.isEmpty()) continue
        val aliases = repeated.associate { call ->
            // Gemini omits its local IDs. Keep that property and isolate image keys.
            val prefix = if (call.id.startsWith(GEMINI_LOCAL_ID_PREFIX)) GEMINI_LOCAL_ID_PREFIX else "call_rivet_"
            var fresh: String
            do { fresh = prefix + next++ } while (!used.add(fresh))
            call.id to fresh
        }
        val target = changed ?: rows.toMutableList().also { changed = it }
        target[i] = row.copy(
            toolCalls = row.toolCalls.map { call -> aliases[call.id]?.let { call.copy(id = it) } ?: call },
            transportState = row.transportState?.let { remapSignatures(it, aliases) },
        )
        val receipt = rows[i + 1]
        target[i + 1] = receipt.copy(toolResults = receipt.toolResults.map { result ->
            aliases[result.callId]?.let { result.copy(callId = it) } ?: result
        })
    }
    return changed ?: rows
}

private fun remapSignatures(raw: String, aliases: Map<String, String>): String {
    val state = parseJsonObject(raw) ?: return raw
    if (state["provider"]?.str() != "gemini") return raw
    val signatures = state["call_signatures"]?.obj() ?: return raw
    val mapped = signatures.mapKeys { (id, _) -> aliases[id] ?: id }
    return JsonObject(state + ("call_signatures" to JsonObject(mapped))).toString()
}

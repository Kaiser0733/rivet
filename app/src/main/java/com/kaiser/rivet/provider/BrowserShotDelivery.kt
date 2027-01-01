package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A model request keeps each sent viewport in its original wire position. The saved transcript keeps all local receipts. */
internal object BrowserShotDelivery {
    private const val NOTE = "No screenshot attached. Use browser_read or browser_find for page text."

    /**
     * The trailing tool row may be followed only by injected Context annotations (for example a
     * refreshed runtime snapshot on an interrupted-turn retry). Those annotations do not end the
     * active tool loop; the screenshot still belongs to the last tool result.
     */
    internal fun trailingToolIndex(messages: List<AgentMessage>): Int =
        messages.indices.lastOrNull { index ->
            val message = messages[index]
            message.role != AgentRole.Context &&
                !(message.role == AgentRole.User && message.provenance != null)
        }?.takeIf { messages[it].role == AgentRole.Tool } ?: -1

    fun latest(messages: List<AgentMessage>): AgentToolResult? {
        val index = trailingToolIndex(messages)
        if (index < 0) return null
        return messages[index].toolResults.lastOrNull { it.name == "browser_shot" }
    }

    fun attached(messages: List<AgentMessage>, images: Map<String, EncodedImage>): String? =
        latest(messages)?.takeIf { it.callId in images }?.imagePath

    fun project(
        messages: List<AgentMessage>,
        images: Map<String, EncodedImage>,
        index: Int = trailingToolIndex(messages),
    ): List<AgentMessage> {
        val row = messages.getOrNull(index) ?: return messages
        if (row.toolResults.none { it.name == "browser_shot" && it.imagePath != null }) return messages
        val results = projectResults(row.toolResults, images)
        if (results == row.toolResults) return messages
        return messages.toMutableList().also { it[index] = row.copy(toolResults = results) }
    }

    /** Project every durable screenshot row the same way on every request. */
    fun projectAll(
        messages: List<AgentMessage>,
        images: Map<String, EncodedImage>,
    ): List<AgentMessage> {
        var changed: MutableList<AgentMessage>? = null
        for ((index, row) in messages.withIndex()) {
            if (row.role != AgentRole.Tool ||
                row.toolResults.none { it.name == "browser_shot" && it.imagePath != null }) continue
            val results = projectResults(row.toolResults, images)
            if (results == row.toolResults) continue
            if (changed == null) changed = messages.toMutableList()
            changed[index] = row.copy(toolResults = results)
        }
        return changed ?: messages
    }

    private fun projectResults(
        results: List<AgentToolResult>,
        images: Map<String, EncodedImage>,
    ): List<AgentToolResult> = results.map { result ->
        if (result.name != "browser_shot" || result.imagePath == null || result.callId in images) result
        else {
            val fields = parseJsonObject(result.content).orEmpty() +
                ("vision_attached" to JsonPrimitive(false)) + ("vision_note" to JsonPrimitive(NOTE))
            result.copy(content = JsonObject(fields).toString(), imagePath = null, imageMime = null)
        }
    }

    fun onRetry(request: AgentRequest, failedPath: String?): AgentRequest {
        if (failedPath == null) return request
        // A saved partial answer may now follow the failed viewport.
        val index = request.messages.indexOfLast { row ->
            row.toolResults.any { it.name == "browser_shot" && it.imagePath == failedPath }
        }
        if (index < 0) return request
        return request.copy(messages = project(request.messages, emptyMap(), index))
    }
}

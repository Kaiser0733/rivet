package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.parseJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A successful execution receipt is not proof that its original payload is present. */
internal object ToolPayload {
    private val reads = setOf("read_file", "read_tool_output", "browser_read", "browser_find", "search_files")
    private val safeId = Regex("[A-Za-z0-9_.:-]{1,128}")

    fun notice(call: AgentToolCall?, source: JsonObject? = null, partial: Boolean = false) = buildJsonObject {
        put("payload_notice", if (partial) "Partial result: some content withheld."
            else "Original content withheld; receipt only, not the output. Re-read if needed; do not repeat actions.")
        if (call != null) {
            // The outer result already has its exact ID. Never copy raw arguments, commands or URLs here.
            if (safeId.matches(call.id) && AgentContext.redact(call.id) == call.id) put("source_call", call.id)
            val args = parseJsonObject(call.arguments)
            fun position(key: String) = sequenceOf(source, args).firstNotNullOfOrNull { obj ->
                (obj?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
            }
            position("offset")?.let { put("offset", it) }
            if (call.name == "browser_read") position("chunk")?.let { put("chunk", it) }
        }
    }

    /** Validate fresh observations before lifecycle, dispatch receipts and the next model step. */
    fun checked(result: AgentToolResult, parsed: JsonObject? = null): AgentToolResult {
        if (result.error || result.name !in reads) return result
        if (result.name != "browser_read") {
            // An empty file, an EOF page or zero hits still have a structured response.
            if (result.content.isNotBlank() && result.content != "null") return result
            return result.copy(error = true, summary = "Read returned no payload",
                content = """{"error":"missing_read_payload","detail":"No read payload. Do not infer content or zero matches."}""")
        }
        val body = parsed ?: parseJsonObject(result.content)
        if (body?.get("state") == JsonPrimitive("browser_user_driving")) return result
        val text = body?.get("text") as? JsonPrimitive
        if (text?.isString == true && text.content.isNotBlank()) return result
        return result.copy(error = true, content = AgentToolError.content("browser_empty"),
            summary = "No browser text returned")
    }

    fun prunedBody(content: String): JsonObject? {
        if ("\"output_pruned\"" !in content) return null
        return parseJsonObject(content)?.takeIf { it["output_pruned"] == JsonPrimitive(true) }
    }

    /** Upgrade saved receipts at projection time. Never append a second result or change stored events. */
    fun forModel(messages: List<AgentMessage>): List<AgentMessage> {
        var updated: MutableList<AgentMessage>? = null
        var calls = emptyList<AgentToolCall>()
        for ((i, message) in messages.withIndex()) {
            when (message.role) {
                AgentRole.Assistant -> calls = message.toolCalls
                AgentRole.User -> calls = emptyList()
                AgentRole.Context -> Unit
                AgentRole.Tool -> {
                    var changed: MutableList<AgentToolResult>? = null
                    for ((j, receipt) in message.toolResults.withIndex()) {
                        if (receipt.error) continue
                        val old = prunedBody(receipt.content)
                        val replacement = when {
                            old != null -> {
                                if ("payload_notice" in old) continue
                                val call = calls.singleOrNull { it.id == receipt.callId && it.name == receipt.name }
                                receipt.copy(content = JsonObject(old + notice(call, old, "workers" in old)).toString())
                            }
                            receipt.name == "browser_read" -> {
                                // Older output-store envelopes already contain an excerpt, not a raw browser object.
                                val body = parseJsonObject(receipt.content)
                                if (body?.get("truncated") == JsonPrimitive(true) &&
                                    listOf("head", "tail", "excerpt").any { key ->
                                        val value = body[key] as? JsonPrimitive
                                        value?.isString == true && value.content.isNotBlank()
                                    }) continue
                                checked(receipt, body)
                            }
                            else -> checked(receipt)
                        }
                        if (replacement === receipt) continue
                        if (changed == null) changed = message.toolResults.toMutableList()
                        changed[j] = replacement
                    }
                    if (changed != null) {
                        if (updated == null) updated = messages.toMutableList()
                        updated[i] = message.copy(toolResults = changed)
                    }
                }
            }
        }
        return updated ?: messages
    }
}

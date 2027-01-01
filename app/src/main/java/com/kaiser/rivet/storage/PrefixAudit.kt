package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.provider.ReasoningLevel
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Per-request prefix evidence for diagnosing cache drops. Never includes prompt or tool text. */
@Serializable
internal data class PrefixState(
    val version: Int = 1,
    val providerId: String = "",
    val model: String = "",
    val reasoning: String = "",
    val endpointHash: String = "",
    val systemHash: String = "",
    val toolsHash: String = "",
    val toolNames: List<String> = emptyList(),
    val messages: List<MessageStamp> = emptyList(),
)

@Serializable
internal data class MessageStamp(val label: String, val digest: String)

internal data class PrefixAuditResult(
    val hash: String,
    val changed: Boolean,
    val change: String?,
)

internal object PrefixAudit {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: PrefixState): String = json.encodeToString(PrefixState.serializer(), state)

    fun decode(raw: String?): PrefixState? =
        raw?.let { runCatching { json.decodeFromString(PrefixState.serializer(), it) }.getOrNull() }

    fun stamp(message: AgentMessage): MessageStamp {
        val label = when (message.role) {
            AgentRole.User -> when {
                message.internalContext != null -> "context:${message.internalContext.kind}"
                message.provenance != null -> "observation:${message.provenance.name.lowercase()}"
                else -> "user"
            }
            AgentRole.Assistant -> if (message.toolCalls.isEmpty()) "assistant"
                else "assistant+calls:" + message.toolCalls.joinToString("+") { it.name }
            AgentRole.Tool -> "tool:" + message.toolResults.joinToString("+") { it.name }
            AgentRole.Context -> "context:${message.internalContext?.kind.orEmpty()}"
        }
        val digest = "%08x%08x".format(
            message.hashCode(),
            Integer.rotateLeft(message.text.hashCode(), 11) xor message.toolResults.hashCode(),
        )
        return MessageStamp(label, digest)
    }

    fun evaluate(
        previous: PrefixState?,
        providerId: String,
        model: String,
        messages: List<AgentMessage>,
        system: String,
        tools: List<AgentToolDefinition>,
        endpoint: String,
        reasoning: ReasoningLevel,
    ): Pair<PrefixAuditResult, PrefixState> {
        val endpointHash = hash(endpoint)
        val systemHash = hash(system)
        val toolsHash = hash(buildString {
            append(tools.size).append(':')
            tools.forEach { tool ->
                part(tool.name)
                part(tool.description)
                part(tool.parameters.toString())
            }
        })
        val stamps = messages.map(::stamp)
        val current = PrefixState(
            providerId = providerId,
            model = model,
            reasoning = reasoning.name,
            endpointHash = endpointHash,
            systemHash = systemHash,
            toolsHash = toolsHash,
            toolNames = tools.map { it.name },
            messages = stamps,
        )
        val hash = hash(buildString {
            part(providerId); part(model); part(reasoning.name); part(endpointHash)
            part(systemHash); part(toolsHash)
            stamps.forEach { stamp -> part(stamp.label); part(stamp.digest) }
        })
        if (previous == null) return PrefixAuditResult(hash, changed = false, change = "first request") to current
        val env = buildList {
            if (previous.providerId != providerId || previous.model != model) add("provider/model")
            if (previous.reasoning != reasoning.name) add("reasoning")
            if (previous.endpointHash != endpointHash) add("endpoint")
            if (previous.systemHash != systemHash) add("system prompt")
            if (previous.toolsHash != toolsHash) {
                val added = current.toolNames.filterNot { it in previous.toolNames }
                val removed = previous.toolNames.filterNot { it in current.toolNames }
                add(buildString {
                    append("tools")
                    if (added.isNotEmpty()) append(" added:").append(added.joinToString(","))
                    if (removed.isNotEmpty()) append(" removed:").append(removed.joinToString(","))
                    if (added.isEmpty() && removed.isEmpty()) append(" schema")
                })
            }
        }
        val before = previous.messages
        val after = stamps
        var common = 0
        while (common < before.size && common < after.size && before[common] == after[common]) common++
        val stable = env.isEmpty() && common == before.size && after.size >= before.size
        val change = when {
            !stable -> when {
                env.isNotEmpty() -> env.joinToString(", ") + " changed" +
                    if (common < before.size || common < after.size) " at message $common" else ""
                common < before.size && common < after.size ->
                    "message $common changed: ${before[common].label} -> ${after[common].label}"
                after.size < before.size ->
                    "history shortened at message ${after.size} (-${before.size - after.size})"
                else -> "message $common changed"
            }
            after.size > before.size -> "appended ${after.size - before.size} message(s)"
            else -> "unchanged"
        }
        return PrefixAuditResult(hash, changed = !stable, change = change) to current
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun StringBuilder.part(value: String) {
        append(value.length).append(':').append(value)
    }
}

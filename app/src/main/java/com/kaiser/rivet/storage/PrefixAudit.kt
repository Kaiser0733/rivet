package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.chat.DurableMediaPaths
import com.kaiser.rivet.plugin.PluginRegistry
import com.kaiser.rivet.provider.ReasoningLevel
import java.io.File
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
    val replayReasoning: Boolean = true,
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
                message.provenance == MessageProvenance.Observation &&
                    message.text.startsWith("Run journal · ") -> "observation:resume_journal"
                message.provenance != null -> "observation:${message.provenance.name.lowercase()}"
                else -> "user"
            }
            AgentRole.Assistant -> if (message.toolCalls.isEmpty()) "assistant"
                else "assistant+calls:" + message.toolCalls.joinToString("+") { it.name }
            AgentRole.Tool -> "tool:" + message.toolResults.joinToString("+") { it.name }
            AgentRole.Context -> "context:${message.internalContext?.kind.orEmpty()}"
        }
        return MessageStamp(label, digest(message))
    }

    private fun fileFingerprint(rawPath: String?): String {
        val path = rawPath?.takeIf { it.isNotBlank() } ?: return ""
        val file = File(DurableMediaPaths.resolve(path))
        if (!file.isFile) return "missing"
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            md.digest().take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
        }.getOrDefault("unreadable")
    }

    // Hash only fields that can reach the provider wire. UI/composer metadata and
    // interruption flags change without changing sent bytes and must not look like a break.
    private fun digest(message: AgentMessage): String {
        val text = buildString {
            part(message.role.name)
            part(message.text)
            message.toolCalls.forEach { call ->
                part(call.id); part(call.name); part(call.arguments)
            }
            message.toolResults.forEach { result ->
                part(result.callId); part(result.name); part(result.content)
                part(result.error.toString()); part(result.imagePath.orEmpty()); part(fileFingerprint(result.imagePath)); part(result.imageMime.orEmpty())
                result.presentedFiles.forEach { part(it.path); part(it.description); part(it.sha256.orEmpty()); part(it.unchanged.toString()) }
                result.projectImages.forEach { part(it.path); part(it.cachePath); part(fileFingerprint(it.cachePath)) }
                result.videoFrames.forEach { part(it.path); part(it.cachePath); part(fileFingerprint(it.cachePath)) }
                result.mediaInputs.forEach { part(it.path); part(fileFingerprint(it.path)); part(it.mime); part(it.modality.name) }
            }
            message.internalContext?.let { context ->
                part(context.kind); part(context.workspaceId.orEmpty()); part(context.scope)
                part(context.content); part(context.digest); part(context.removed.toString())
                part(context.order.toString())
                context.projectFiles.forEach { file -> part(file.path); part(file.content); part(file.order.toString()) }
            }
            message.transportState?.let { part(it) }
            message.userImagePath?.let { part(it); part(fileFingerprint(it)) }
            message.userImagePaths.forEach { part(it); part(fileFingerprint(it)) }
            message.mediaInputs.forEach { part(it.path); part(fileFingerprint(it.path)); part(it.mime); part(it.modality.name) }
            message.videoAttachments.forEach { part(it.toString()) }
            message.reasoning?.let { reasoning ->
                part(reasoning.provider); part(reasoning.model)
                reasoning.blocks.forEach { block ->
                    part(block.text); part(block.signature.orEmpty()); part(block.redacted.toString())
                }
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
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
        replayReasoning: Boolean = true,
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
            replayReasoning = replayReasoning,
            endpointHash = endpointHash,
            systemHash = systemHash,
            toolsHash = toolsHash,
            toolNames = tools.map { it.name },
            messages = stamps,
        )
        val hash = hash(buildString {
            part(providerId); part(model); part(reasoning.name); part(replayReasoning.toString()); part(endpointHash)
            part(systemHash); part(toolsHash)
            stamps.forEach { stamp -> part(stamp.label); part(stamp.digest) }
        })
        if (previous == null) return PrefixAuditResult(hash, changed = false, change = "first request") to current
        val env = buildList {
            if (previous.providerId != providerId || previous.model != model) add("provider/model")
            if (previous.reasoning != reasoning.name) add("reasoning")
            if (previous.replayReasoning != replayReasoning) add("reasoning replay")
            if (previous.endpointHash != endpointHash) add("endpoint")
            if (previous.systemHash != systemHash) add("system prompt")
            if (previous.toolsHash != toolsHash) {
                val added = current.toolNames.filterNot { it in previous.toolNames }
                val removed = previous.toolNames.filterNot { it in current.toolNames }
                val pluginBoundary = (added + removed).let { diff ->
                    diff.isNotEmpty() && diff.all { it == PluginRegistry.TOOL }
                }
                add(buildString {
                    append("tools")
                    if (added.isNotEmpty()) append(" added:").append(added.joinToString(","))
                    if (removed.isNotEmpty()) append(" removed:").append(removed.joinToString(","))
                    if (added.isEmpty() && removed.isEmpty()) append(" schema")
                    if (pluginBoundary) append(" (intentional plugin boundary)")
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
                common < before.size && common < after.size && before[common].label == "observation:resume_journal" ->
                    "message $common changed (intentional resume boundary): ${before[common].label} -> ${after[common].label}"
                common < before.size && common < after.size ->
                    "message $common changed: ${before[common].label} -> ${after[common].label}"
                after.size < before.size ->
                    "history shortened at message ${after.size} (-${before.size - after.size})"
                else -> "message $common changed"
            }
            else -> null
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

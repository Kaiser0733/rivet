package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AttachmentType
import com.kaiser.rivet.agent.MediaInput
import com.kaiser.rivet.agent.attachmentObservation
import com.kaiser.rivet.chat.DurableMediaPaths
import com.kaiser.rivet.chat.MAX_INLINE_MEDIA_BYTES
import com.kaiser.rivet.chat.hasMediaWire
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class PreparedMedia(
    val messages: List<AgentMessage>,
    val payloads: Map<MediaInput, String>,
)

internal object ProviderMediaAttachments {
    fun prepare(messages: List<AgentMessage>, config: ProviderConfig, model: String,
                omit: InputModality? = null): PreparedMedia {
        if (messages.none { it.mediaInputs.isNotEmpty() || it.toolResults.any { result -> result.mediaInputs.isNotEmpty() } }) {
            return PreparedMedia(messages, emptyMap())
        }
        val inputs = InputCapability.resolve(config, model)
        val payloads = linkedMapOf<MediaInput, String>()
        var budget = MAX_INLINE_MEDIA_BYTES
        fun available(media: List<MediaInput>): Pair<List<MediaInput>, List<String>> {
            val sent = mutableListOf<MediaInput>()
            val notes = mutableListOf<String>()
            for (part in media) {
                val type = AttachmentType(part.modality, part.mime)
                val bytes = if (part.modality != omit && inputs[part.modality] != false && config.hasMediaWire(type)) {
                    read(File(DurableMediaPaths.resolve(part.path)), budget)
                } else null
                if (bytes != null) {
                    budget -= bytes.size
                    payloads[part] = Base64.getEncoder().encodeToString(bytes)
                    sent += part
                } else if (!part.extractedTrack) {
                    notes += "Rivet couldn't attach this ${part.modality.label.lowercase()}."
                }
            }
            return sent to notes.distinct()
        }
        // Earlier media stays in its original message. Replacing it on later turns
        // would invalidate the provider's cached prefix. The inline budget is spent
        // oldest-first so an appended attachment cannot erase what was already sent.
        val prepared = messages.flatMap { message ->
            when {
                message.role == AgentRole.User && message.mediaInputs.isNotEmpty() -> {
                    val (sent, notes) = available(message.mediaInputs)
                    val cleaned = message.copy(mediaInputs = sent)
                    if (notes.isEmpty()) listOf(cleaned) else listOf(cleaned, attachmentObservation(notes.joinToString(" ")))
                }
                message.role == AgentRole.Tool -> listOf(
                    message.copy(toolResults = message.toolResults.map { result ->
                        if (result.mediaInputs.isEmpty()) return@map result
                        val (sent, notes) = available(result.mediaInputs)
                        if (notes.isEmpty()) result.copy(mediaInputs = sent) else {
                            val original = parseJsonObject(result.content)
                                ?: JsonObject(mapOf("output" to JsonPrimitive(result.content)))
                            result.copy(
                                content = JsonObject(original + ("media_note" to JsonPrimitive(notes.joinToString(" ")))).toString(),
                                mediaInputs = sent,
                            )
                        }
                    })
                )
                else -> listOf(message)
            }
        }
        return PreparedMedia(prepared, payloads)
    }

    private fun read(file: File, limit: Long): ByteArray? {
        val size = file.length()
        if (size !in 1..limit) return null
        return try {
            val bytes = ByteArray(size.toInt())
            DataInputStream(file.inputStream()).use {
                it.readFully(bytes)
                if (it.read() != -1) return null
            }
            bytes
        } catch (_: IOException) {
            null
        }
    }
}

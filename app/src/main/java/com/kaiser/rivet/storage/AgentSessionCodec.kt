package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal data class EncodedAgentSession(
    val value: String,
    val byteSize: Int,
)

internal object AgentSessionCodec {
    // Hard emergency guard for a pathological projection. The model token budget
    // is the normal compaction gate; this is not a context-window threshold.
    const val MAX_SERIALIZED_BYTES = 8 * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(AgentMessage.serializer())

    fun encode(messages: List<AgentMessage>): EncodedAgentSession {
        val value = json.encodeToString(serializer, messages)
        val byteSize = value.toByteArray(Charsets.UTF_8).size
        return EncodedAgentSession(value, byteSize)
    }

    fun fits(messages: List<AgentMessage>, reservedEncodedBytes: Int = 0): Boolean {
        require(reservedEncodedBytes >= 0)
        val value = json.encodeToString(serializer, messages)
        return value.toByteArray(Charsets.UTF_8).size.toLong() + reservedEncodedBytes <= MAX_SERIALIZED_BYTES
    }

    fun decode(raw: String?): List<AgentMessage> {
        if (raw == null) return emptyList()
        return try {
            json.decodeFromString(serializer, raw)
        } catch (_: SerializationException) {
            emptyList()
        }
    }
}

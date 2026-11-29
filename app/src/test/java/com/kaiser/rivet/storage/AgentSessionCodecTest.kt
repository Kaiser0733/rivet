package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSessionCodecTest {
    @Test
    fun encodedUtf8RepresentationWithinLimitRoundTrips() {
        val messages = listOf(AgentMessage.user("hello 🙂"))

        val encoded = AgentSessionCodec.encode(messages)

        assertEquals(encoded.value.toByteArray(Charsets.UTF_8).size, encoded.byteSize)
        assertTrue(encoded.byteSize < AgentSessionCodec.MAX_SERIALIZED_BYTES)
        assertEquals(messages, AgentSessionCodec.decode(encoded.value))
    }

    @Test fun largeSerializedSessionRoundTrips() {
        val messages = listOf(AgentMessage.user("🙂".repeat(140_000)))
        val encoded = AgentSessionCodec.encode(messages)
        assertTrue(encoded.byteSize > 512 * 1024)
        assertEquals(messages, AgentSessionCodec.decode(encoded.value))
    }

    @Test fun storedOversizedSessionStillDecodes() {
        val text = "x".repeat(512 * 1024)
        val raw = """[{"role":"user","text":"$text"}]"""
        assertEquals(listOf(AgentMessage.user(text)), AgentSessionCodec.decode(raw))
    }

}

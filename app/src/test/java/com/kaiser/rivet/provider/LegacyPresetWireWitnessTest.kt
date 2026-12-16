package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Actual loopback HTTP bodies, with no provider key/network quota. */
class LegacyPresetWireWitnessTest {
    @Test fun legacyDefaultStillSendsTheExactParentBytes() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val conf = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "FIXTURE", url, "test-model")
            val tools = listOf(
                AgentToolDefinition("read_note", "Read the test note", JsonObject(mapOf("type" to JsonPrimitive("object")))),
                AgentToolDefinition("find_note", "Find the test note", JsonObject(mapOf("type" to JsonPrimitive("object")))),
            )
            val msgs = listOf(
                AgentMessage.user("Read the fixture."),
                AgentMessage.assistant("", listOf(AgentToolCall("fixture_call", "read_note", "{}"))),
                AgentMessage.tools(listOf(AgentToolResult("fixture_call", "read_note", "test-only"))),
                AgentMessage.assistant("Fixture read."),
                AgentMessage.user("Continue."),
            )
            for ((kind, choice) in listOf("default" to UserPromptChoice.Defaults,
                "saved-global-custom" to UserPromptChoice.edited(UserPromptMode.Custom, "Saved legacy guidance."))) {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
                val composed = PromptComposition.build(conf, false, tools, choice)
                assertEquals("ok", providerClient(conf, "test-only").streamAgent(
                    AgentRequest(conf.model, msgs, composed.system, ReasoningLevel.Default, composed.tools)) {}.text)
                val raw = checkNotNull(server.takeRequest(4, TimeUnit.SECONDS)).body.readByteArray()
                val hash = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
                println("legacy-wire $kind ${raw.size} $hash")
                assertTrue(raw.isNotEmpty())
                assertEquals("parent wire: $kind", parentHashes.getValue(kind), hash)
            }
        }
    }

    private val parentHashes = mapOf("default" to "04024f168946acced83a525fd3b9e46ec5f3c45572fd4e7ac3472ac530181fd6", "saved-global-custom" to "9e0c11e4544d38f4ce2b6ed9f2d9b44ad88f0320be91d46078da05169814bf6e")
}

package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolIdScopeJiTTest {
    private val server = MockWebServer().apply { start() }
    @After fun close() = server.shutdown()

    private fun pair(id: String, n: Int) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(id, "read_file", """{"path":"$n"}""")),
            """{"provider":"gemini","call_signatures":{"$id":"sig$n"}}"""),
        AgentMessage.tools(listOf(AgentToolResult(id, "read_file", """{"n":$n}"""))),
    )
    private val history = listOf(AgentMessage.user("Read")) + pair("call_0", 1) + pair("call_0", 2)

    private suspend fun post(type: ProviderType, messages: List<AgentMessage>): JsonObject {
        val config = ProviderConfig(id = "fixture", type = type, name = "local",
            baseUrl = server.url("/v1").toString().trimEnd('/'), model = "fixture")
        val reply = when (type) {
            ProviderType.ChatGptPlan -> listOf("""{"type":"response.output_text.delta","delta":"ok"}""",
                """{"type":"response.completed","response":{}}""")
            ProviderType.Gemini -> listOf(
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}""")
            ProviderType.Anthropic -> listOf(
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"ok"}}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""")
            else -> listOf("""{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""", "[DONE]")
        }
        server.enqueue(MockResponse().setBody(reply.joinToString("") { "data: $it\n\n" })
            .setHeader("Content-Type", "text/event-stream"))
        providerClient(config, "fixture").streamAgent(AgentRequest(config.model, messages,
            "fixed", ReasoningLevel.Default, emptyList())) {}
        return Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    }

    private fun checkIds(calls: List<String>, results: List<String>) {
        assertEquals(calls, results)
        assertEquals(2, calls.distinct().size)
        assertEquals("call_0", calls.first())
    }

    @Test fun pendingCallCannotEscapeToAnyProvider() = runBlocking {
        for (type in listOf(ProviderType.OpenAiCompatible, ProviderType.ChatGptPlan,
                ProviderType.Anthropic, ProviderType.Gemini)) {
            val failure = runCatching { post(type, history.dropLast(1)) }.exceptionOrNull()
            assertTrue(failure is ProviderError.InvalidResponse)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun chatCompletionsAppendAndRetryKeepTheOldPrefixAndBothValidCalls() = runBlocking {
        suspend fun wire(rows: List<AgentMessage>) =
            post(ProviderType.OpenAiCompatible, rows).getValue("messages").jsonArray
        val prefix = wire(history.take(3))
        val extended = wire(history)
        assertEquals(prefix.toList(), extended.take(prefix.size))
        assertEquals(extended, wire(history))
        val calls = extended.flatMap { it.jsonObject["tool_calls"]?.jsonArray.orEmpty() }
            .map { it.jsonObject.getValue("id").jsonPrimitive.content }
        val results = extended.mapNotNull { it.jsonObject["tool_call_id"]?.jsonPrimitive?.content }
        checkIds(calls, results)
        val collision = wire(history + pair(calls.last(), 3))
        assertEquals(extended.toList(), collision.take(extended.size))
        assertEquals(3, collision.mapNotNull { it.jsonObject["tool_call_id"] }.distinct().size)
    }

    @Test fun responsesUsesTheSameIdsForOutputsAndTheirCalls() = runBlocking {
        val input = post(ProviderType.ChatGptPlan, history).getValue("input").jsonArray
        fun ids(type: String) = input.filter { it.jsonObject["type"]?.jsonPrimitive?.content == type }
            .map { it.jsonObject.getValue("call_id").jsonPrimitive.content }
        checkIds(ids("function_call"), ids("function_call_output"))
    }

    @Test fun messagesUsesTheSameIdsForResultsAndTheirToolUseBlocks() = runBlocking {
        val messages = post(ProviderType.Anthropic, history).getValue("messages").jsonArray
        val blocks = messages.drop(1).flatMap { it.jsonObject.getValue("content").jsonArray }
        checkIds(blocks.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content },
            blocks.mapNotNull { it.jsonObject["tool_use_id"]?.jsonPrimitive?.content })
    }

    @Test fun geminiRetainsSignaturesAndNeverLeaksItsLocalIdsOnTheWire() = runBlocking {
        val local = "_rivet_gemini_1"
        val rows = history + pair(local, 3) + pair(local, 4)
        val body = post(ProviderType.Gemini, rows)
        val parts = body.getValue("contents").jsonArray.flatMap { it.jsonObject.getValue("parts").jsonArray }
        fun ids(type: String) = parts.mapNotNull { it.jsonObject[type]?.jsonObject?.get("id")?.jsonPrimitive?.content }
        assertFalse(local in body.toString())
        assertEquals(listOf("sig1", "sig2", "sig3", "sig4"),
            parts.mapNotNull { it.jsonObject["thoughtSignature"]?.jsonPrimitive?.content })
        checkIds(ids("functionCall"), ids("functionResponse"))
        val other = post(ProviderType.OpenAiCompatible, rows).getValue("messages").jsonArray
        assertEquals(4, other.mapNotNull { it.jsonObject["tool_call_id"] }.distinct().size)
        assertTrue(rows.last().toolResults.single().callId == local)
    }
}

package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallRepairJiTTest {
    private val tools = listOf(
        AgentToolDefinition("read_file", "Read a file.", Json.parseToJsonElement(
            """{"type":"object","properties":{"path":{"type":"string"},"offset":{"type":"integer","minimum":0}},"required":["path"],"additionalProperties":false}"""
        ).jsonObject),
        AgentToolDefinition("write_file", "Write a file.", Json.parseToJsonElement(
            """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"],"additionalProperties":false}"""
        ).jsonObject),
    )

    private class Attempt(
        val requests: MutableList<List<AgentMessage>> = mutableListOf(),
        val prepared: MutableList<AgentToolCall> = mutableListOf(),
        val messages: MutableList<AgentMessage> = mutableListOf(),
    )

    private fun loop(responses: List<AgentResponse>, attempt: Attempt = Attempt()): Pair<AgentLoop, Attempt> {
        var next = 0
        val loop = AgentLoop(
            requestModel = { messages, _, _ ->
                attempt.requests += messages.toList()
                responses.getOrNull(next++) ?: AgentResponse(text = "Done")
            },
            prepareTool = { call ->
                attempt.prepared += call
                val args = Json.parseToJsonElement(call.arguments).jsonObject
                val path = (args["path"] as? JsonPrimitive)?.content ?: error("missing path")
                PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) {
                    AgentToolResult(call.id, call.name, """{"path":"$path"}""")
                }
            },
            requestApproval = { true },
        )
        return loop to attempt
    }

    private suspend fun run(
        responses: List<AgentResponse>,
        initial: List<AgentMessage> = listOf(AgentMessage.user("Please read the note.")),
    ): Pair<AgentRunResult?, Throwable?> {
        val (loop, attempt) = loop(responses)
        val result = runCatching {
            loop.run(initial, tools, onMessage = { attempt.messages += it },
                currentAutonomyMode = { AutonomyMode.Yolo })
        }
        lastAttempt = attempt
        return result.getOrNull() to result.exceptionOrNull()
    }

    private var lastAttempt: Attempt = Attempt()

    private fun toolResults(): List<AgentToolResult> =
        lastAttempt.messages.filter { it.role == AgentRole.Tool }.flatMap { it.toolResults }

    private fun assistantCalls(): List<AgentToolCall> =
        lastAttempt.messages.filter { it.role == AgentRole.Assistant }.flatMap { it.toolCalls }

    private fun assertAppendOnlyTail() {
        val requests = lastAttempt.requests
        for (index in 1 until requests.size) {
            val previous = requests[index - 1]
            val current = requests[index]
            assertTrue("request ${index + 1} must keep the earlier conversation as a strict prefix",
                current.size > previous.size && current.take(previous.size) == previous)
        }
        assertEquals("initial user message must stay first", "Please read the note.",
            lastAttempt.requests.first().first().text)
    }

    @Test fun trailingCommaArgsAreRepairedAndExecutedNormally() = runBlocking<Unit> {
        val call = AgentToolCall("c1", "read_file", """{"path":"note.txt",}""")
        val (result, error) = run(listOf(
            AgentResponse(toolCalls = listOf(call)),
            AgentResponse(text = "Done"),
        ))
        assertEquals(null, error)
        assertEquals(AgentStopReason.Completed, result?.stopReason)
        assertEquals(1, lastAttempt.prepared.size)
        assertEquals("""{"path":"note.txt"}""", lastAttempt.prepared.single().arguments)
        assertFalse(toolResults().single().error)
        assertEquals("""{"path":"note.txt"}""", assistantCalls().single().arguments)
        assertAppendOnlyTail()
    }

    @Test fun truncatedClosingBracesAreRepairedAndExecutedNormally() = runBlocking<Unit> {
        val call = AgentToolCall("c1", "read_file", """{"path":"note.txt"""")
        val (result, error) = run(listOf(
            AgentResponse(toolCalls = listOf(call)),
            AgentResponse(text = "Done"),
        ))
        assertEquals(null, error)
        assertEquals(AgentStopReason.Completed, result?.stopReason)
        assertEquals("""{"path":"note.txt"}""", lastAttempt.prepared.single().arguments)
        assertFalse(toolResults().single().error)
        assertAppendOnlyTail()
    }

    @Test fun unescapedControlCharactersAreRepairedAndExecutedNormally() = runBlocking<Unit> {
        val raw = "{\"path\":\"note.txt\",\"content\":\"line1\nline2\tend\"}"
        val call = AgentToolCall("c1", "write_file", raw)
        val (result, error) = run(listOf(
            AgentResponse(toolCalls = listOf(call)),
            AgentResponse(text = "Done"),
        ))
        assertEquals(null, error)
        assertEquals(AgentStopReason.Completed, result?.stopReason)
        val prepared = lastAttempt.prepared.single().arguments
        val args = Json.parseToJsonElement(prepared).jsonObject
        assertEquals("note.txt", (args["path"] as JsonPrimitive).content)
        assertEquals("line1\nline2\tend", (args["content"] as JsonPrimitive).content)
        assertFalse("stored call must have valid escaped JSON", '\t' in prepared)
        assertFalse(toolResults().single().error)
        assertAppendOnlyTail()
    }

    @Test fun schemaInvalidAndGarbageCallsReturnExactErrorAndModelRetries() = runBlocking<Unit> {
        val bad = AgentToolCall("bad", "read_file", """{"wrong":"value"}""")
        val retry = AgentToolCall("good", "read_file", """{"path":"retry.txt"}""")
        val (result, error) = run(listOf(
            AgentResponse(toolCalls = listOf(bad)),
            AgentResponse(toolCalls = listOf(retry)),
            AgentResponse(text = "Done"),
        ))
        assertEquals(null, error)
        assertEquals(AgentStopReason.Completed, result?.stopReason)
        assertEquals(1, lastAttempt.prepared.size)
        assertEquals("good", lastAttempt.prepared.single().id)
        val feedback = toolResults().first()
        assertTrue(feedback.error)
        assertTrue(feedback.content, "\"error\":\"invalid_arguments\"" in feedback.content)
        assertTrue(feedback.content, "\"detail\":\"missing required argument 'path'\"" in feedback.content)
        assertTrue(feedback.content, "\"received_arguments\":" in feedback.content)
        assertTrue(feedback.content, "Required arguments: path (string)." in feedback.content)
        assertFalse(toolResults().last().error)
        assertAppendOnlyTail()

        val garbage = AgentToolCall("garbage", "read_file", "not json")
        val retry2 = AgentToolCall("good2", "read_file", """{"path":"retry2.txt"}""")
        lastAttempt = Attempt()
        val (result2, error2) = run(listOf(
            AgentResponse(toolCalls = listOf(garbage)),
            AgentResponse(toolCalls = listOf(retry2)),
            AgentResponse(text = "Done"),
        ))
        assertEquals(null, error2)
        assertEquals(AgentStopReason.Completed, result2?.stopReason)
        val garbageFeedback = toolResults().first()
        assertTrue(garbageFeedback.error)
        assertTrue(garbageFeedback.content, "\"detail\":\"arguments must be one JSON object\"" in garbageFeedback.content)
        assertTrue(garbageFeedback.content, "\"received_arguments\":\"not json\"" in garbageFeedback.content)
        assertEquals("good2", lastAttempt.prepared.single().id)
        assertAppendOnlyTail()
    }

    @Test fun unrepairableArgumentsExhaustAfterThreeAttemptsWithRealErrorAndRetry() = runBlocking<Unit> {
        val bad = AgentToolCall("bad", "read_file", """{"path":""")
        val responses = List(5) { AgentResponse(toolCalls = listOf(bad.copy(id = "bad-$it"))) }
        lastAttempt = Attempt()
        val (loop, attempt) = loop(responses + AgentResponse(text = "Done"))
        val failure = runCatching {
            loop.run(listOf(AgentMessage.user("Please read the note.")), tools,
                onMessage = { attempt.messages += it }, currentAutonomyMode = { AutonomyMode.Yolo })
        }.exceptionOrNull()
        lastAttempt = attempt
        assertNotNull("malformed tool arguments must stop the turn instead of looping", failure)
        assertTrue("expected ProviderError.InvalidResponse, got $failure", failure is ProviderError.InvalidResponse)
        val error = failure as ProviderError.InvalidResponse
        val shown = error.text()
        assertTrue(shown, shown.contains("3 attempts"))
        assertTrue(shown, shown.contains("Last error: read_file:"))
        assertTrue("the model's malformed argument detail must reach the user",
            shown.contains("ambiguous") || shown.contains("one JSON object") || shown.contains("invalid JSON"))
        assertEquals("initial request plus two feedback retries", 3, attempt.requests.size)
        assertEquals(0, attempt.prepared.size)
        val results = toolResults()
        assertEquals(3, results.size)
        assertTrue(results.all { it.error })
        assertTrue(results.all { "\"invalid_arguments\"" in it.content })
        assertEquals(3, attempt.messages.count { it.role == AgentRole.Assistant })
        assertEquals("error feedback lives only in the conversation tail", "Please read the note.",
            attempt.requests.last().first().text)
        assertEquals("no request was blindly resent", attempt.requests[1].take(attempt.requests[0].size), attempt.requests[0])
    }
}

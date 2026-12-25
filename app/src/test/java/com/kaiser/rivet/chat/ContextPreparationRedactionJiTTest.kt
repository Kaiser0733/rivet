package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class ContextPreparationRedactionJiTTest {
    private val provider = object : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit) = AgentResponse(text = "fixture")
    }

    private val config = ProviderConfig("provider", ProviderType.OpenAiCompatible, "Fixture",
        "https://example.invalid", "fixture")

    private fun transcript(turns: Int): List<AgentMessage> = buildList {
        repeat(turns) { turn ->
            add(AgentMessage.user("Question $turn " + "u".repeat(120)))
            val call = AgentToolCall("call-$turn", "read_file", "{\"path\":\"src/File$turn.kt\"}")
            add(AgentMessage.assistant("", listOf(call), reasoning = AgentReasoning(
                "fixture", "model", listOf(AgentReasoningBlock("thinking " + "t".repeat(300))))))
            add(AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
                "{\"content\":\"${"x".repeat(900)}\"}"))))
            add(AgentMessage.assistant("Answer $turn " + "a".repeat(400)))
        }
    }

    private fun preparation(redactions: List<String>) = ContextPreparation(
        store = null, sessionId = null, client = provider, config = config,
        turnId = "turn-redaction", initialSummary = "", useRequestEstimate = true,
        redactions = redactions,
    ) { rows, system -> AgentRequest("model", rows, system, ReasoningLevel.Default, emptyList()) }

    @Test fun repeatedRequestsReuseTheirRedactedMessageCopies() {
        val secret = "sk-test-secret-value-1234567890"
        val messages = listOf(
            AgentMessage.user("Use $secret for this fixture."),
            AgentMessage.assistant("Acknowledged."),
        )
        val preparation = preparation(listOf(secret))
        val first = preparation.requestFor(messages)
        val second = preparation.requestFor(messages)
        assertFalse(first.messages[0].text.contains(secret))
        assertSame(first.messages[0], second.messages[0])
        assertSame(first.messages[1], second.messages[1])
    }

    @Test fun longChatRequestForStopsRedactingTheSameRowsEveryRound() {
        val messages = transcript(100)
        val preparation = preparation(listOf(
            "sk-test-secret-value-1234567890",
            "another-secret-token-value",
        ))
        val started = System.nanoTime()
        repeat(10) { preparation.requestFor(messages) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
        println("PERF|context.requestFor_10x_long_chat|ms=$elapsedMs")
    }
}

package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningReplayTest {
    private fun reasoning(provider: String, model: String, text: String, signature: String? = null) =
        AgentReasoning(provider, model, listOf(AgentReasoningBlock(text, signature)))

    @Test fun aStoredReasoningTraceSurvivesTheSessionCodec() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("deepseek", "deepseek-chat", "Plan"), interrupted = true)

        val roundTrip = com.kaiser.rivet.storage.AgentSessionCodec.decode(
            com.kaiser.rivet.storage.AgentSessionCodec.encode(listOf(message)).value).single()

        assertEquals("Plan", requireNotNull(roundTrip.reasoning).text)
        assertTrue(roundTrip.interrupted)
    }

    @Test fun signedAnthropicThinkingIsRebuiltBeforeTheAnswer() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("anthropic", "claude-x", "Plan", "sig-1"))

        val content = anthropicMessage(message, model = "claude-x")["content"]!!.jsonArray

        assertEquals("thinking", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Plan", content[0].jsonObject["thinking"]!!.jsonPrimitive.content)
        assertEquals("sig-1", content[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("text", content[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun unsignedThinkingIsNeverSentBack() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("anthropic", "claude-x", "Plan", null))

        val content = anthropicMessage(message, model = "claude-x")["content"]!!.jsonArray

        assertEquals(1, content.size)
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun foreignSignedThinkingIsWithheldWithoutAnError() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("anthropic", "claude-old", "Plan", "foreign-sig"))

        val content = anthropicMessage(message, model = "gemini-new")["content"]!!.jsonArray

        assertEquals(1, content.size)
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun signedGeminiThoughtIsRebuiltAsAThoughtPart() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("gemini", "gemini-x", "Plan", "thought-sig"))

        val parts = geminiMessage(message, model = "gemini-x")["parts"]!!.jsonArray

        assertEquals("Plan", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(true, parts[0].jsonObject["thought"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("thought-sig", parts[0].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)
    }

    @Test fun deepSeekGetsItsReasoningContentBack() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("deepseek", "deepseek-chat", "Plan"))

        val wire = openAiMessages(message, provider = "deepseek", model = "deepseek-chat").single()

        assertEquals("Plan", wire["reasoning_content"]!!.jsonPrimitive.content)
    }

    @Test fun openAiOfficialDoesNotGetAnUnknownReasoningField() {
        val message = AgentMessage.assistant("Answer", reasoning =
            reasoning("openai", "gpt-x", "Plan"))

        val wire = openAiMessages(message, provider = "openai", model = "gpt-x").single()

        assertNull(wire["reasoning_content"])
    }

    @Test fun replayingDoesNotMutateTheEarlierTranscript() {
        val history = listOf(
            AgentMessage.user("First"),
            AgentMessage.assistant("Answer", reasoning =
                reasoning("deepseek", "deepseek-chat", "Plan")),
        )
        val before = Json.encodeToString(ListSerializer(AgentMessage.serializer()), history)

        openAiMessages(history[1], provider = "deepseek", model = "deepseek-chat")

        assertEquals(before, Json.encodeToString(ListSerializer(AgentMessage.serializer()), history))
    }

    @Test fun oldestReasoningDropsFirstAndNewestSurvivesWhole() {
        val first = AgentMessage.assistant("one", reasoning =
            reasoning("deepseek", "m", "oldest"))
        val second = AgentMessage.assistant("two", reasoning =
            reasoning("deepseek", "m", "middle"))
        val newest = AgentMessage.assistant("three", reasoning =
            reasoning("deepseek", "m", "newest plan"))

        val trimmed = requireNotNull(AgentContext.dropOldestReasoning(listOf(first, second, newest)))

        assertNull(trimmed[0].reasoning)
        assertEquals("newest plan", requireNotNull(trimmed[2].reasoning).text)
        assertTrue(trimmed[1].reasoning == null || trimmed[1].reasoning?.text == "middle")
    }
}

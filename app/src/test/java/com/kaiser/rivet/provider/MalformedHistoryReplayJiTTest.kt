package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MalformedHistoryReplayJiTTest {
    private fun assistant(arguments: String) =
        AgentMessage.assistant("", listOf(AgentToolCall("call-1", "read_file", arguments)))

    @Test fun oldMalformedHistoryIsRepairedOrNeutralizedOnEveryProviderReplay() {
        val malformed = """{"path":"a.txt",}"""
        val garbage = "not json"

        for (raw in listOf(malformed, garbage)) {
            val openAi = openAiMessages(assistant(raw)).single()
            val arguments = openAi["tool_calls"]!!.jsonArray.single().jsonObject["function"]!!.jsonObject["arguments"]!!
                .jsonPrimitive.content
            val parsedOpenAi = parseJsonObject(arguments)
            assertNotNull("OpenAI replay must contain valid JSON, got $arguments", parsedOpenAi)
            if (raw == malformed) assertEquals("a.txt", parsedOpenAi!!["path"]?.jsonPrimitive?.content)

            val responses = responsesInputItems(assistant(raw)).single()
            val responsesArgs = responses["arguments"]!!.jsonPrimitive.content
            assertNotNull("Responses replay must contain valid JSON, got $responsesArgs", parseJsonObject(responsesArgs))

            val anthropic = anthropicMessage(assistant(raw))
            val input = anthropic["content"]!!.jsonArray.single().jsonObject["input"]!!.jsonObject
            if (raw == malformed) assertEquals("a.txt", input["path"]?.jsonPrimitive?.content)

            val gemini = geminiMessage(assistant(raw))
            val args = gemini["parts"]!!.jsonArray.single().jsonObject["functionCall"]!!.jsonObject["args"]!!.jsonObject
            if (raw == malformed) assertEquals("a.txt", args["path"]?.jsonPrimitive?.content)
            else assertEquals(0, args.size)
        }
    }

    @Test fun validHistoricalArgumentsStayByteIdenticalForPrefixStability() {
        val valid = """{ "path" : "a.txt" }"""
        val openAi = openAiMessages(assistant(valid)).single()
        val arguments = openAi["tool_calls"]!!.jsonArray.single().jsonObject["function"]!!.jsonObject["arguments"]!!
            .jsonPrimitive.content
        assertEquals(valid, arguments)
        val responsesArgs = responsesInputItems(assistant(valid)).single()["arguments"]!!.jsonPrimitive.content
        assertEquals(valid, responsesArgs)
        val anthropic = anthropicMessage(assistant(valid))
        val input = anthropic["content"]!!.jsonArray.single().jsonObject["input"]!!.jsonObject
        assertEquals(JsonPrimitive("a.txt"), input["path"])
        val gemini = geminiMessage(assistant(valid))
        val args = gemini["parts"]!!.jsonArray.single().jsonObject["functionCall"]!!.jsonObject["args"]!!.jsonObject
        assertEquals(JsonPrimitive("a.txt"), args["path"])
    }
}

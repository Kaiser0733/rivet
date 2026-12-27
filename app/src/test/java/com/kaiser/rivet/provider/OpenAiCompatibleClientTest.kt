package com.kaiser.rivet.provider

import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun config(
        type: ProviderType = ProviderType.OpenAiCompatible,
        model: String = "test-model",
    ) = ProviderConfig(
        id = "test",
        type = type,
        name = "test",
        baseUrl = server.url("/v1").toString().trimEnd('/'),
        model = model,
    )

    @Test
    fun listModelsParsesIds() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"data":[{"id":"m-b"},{"id":"m-a"}]}"""),
        )
        val models = OpenAiCompatibleClient(config(), "key").listModels()
        assertEquals(listOf("m-a", "m-b"), models.map { it.id })
    }

    @Test
    fun openRouterModelLimitIsScopedToItsProvider() = runTest {
        val listing = """{"data":[{"id":"m","context_length":32000,"top_provider":{"context_length":16000,"max_completion_tokens":1000}}]}"""
        server.enqueue(MockResponse().setBody(listing))
        val routed = OpenAiCompatibleClient(config(ProviderType.OpenRouter), "key").listModels().single()
        assertEquals(16000, routed.inputLimitTokens)
        assertEquals(1000, routed.outputLimitTokens)
        val selected = config(ProviderType.OpenRouter).selectListedModel(routed)
        assertEquals(1000, selected.openRouterOutputCeiling())
        assertEquals(null, selected.copy(model = "other").openRouterOutputCeiling())
        assertEquals(null, selected.copy(baseUrl = "https://other.invalid/v1").openRouterOutputCeiling())

        server.enqueue(MockResponse().setBody(listing))
        val custom = OpenAiCompatibleClient(config(ProviderType.OpenAiCompatible), "key").listModels().single()
        assertEquals(16000, custom.inputLimitTokens)
        assertEquals(1000, custom.outputLimitTokens)
        val customSelected = config(ProviderType.OpenAiCompatible).selectListedModel(custom)
        assertEquals(16000, customSelected.resolvedContextWindowTokens())
        assertEquals(null, customSelected.openRouterOutputCeiling())
    }

    @Test
    fun listModelsDetectsContextLengthFromCompatibleModelPayloads() = runTest {
        val listing = """{"data":[
            {"id":"glm-5.1","context_window":200000,"max_output_tokens":16384},
            {"id":"local-vllm","max_model_len":131072},
            {"id":"nested","limits":{"context_length":65536,"max_completion_tokens":8192}}
        ]}"""
        server.enqueue(MockResponse().setBody(listing))
        val models = OpenAiCompatibleClient(config(ProviderType.OpenAiCompatible), "key").listModels()
            .associateBy { it.id }
        assertEquals(200000, models.getValue("glm-5.1").inputLimitTokens)
        assertEquals(16384, models.getValue("glm-5.1").outputLimitTokens)
        assertEquals(131072, models.getValue("local-vllm").inputLimitTokens)
        assertEquals(65536, models.getValue("nested").inputLimitTokens)
        assertEquals(8192, models.getValue("nested").outputLimitTokens)
    }

    @Test
    fun manualMaxOutputTokensSentOnlyWhenSetOnCompatibleProvider() = runTest {
        val unset = config(ProviderType.OpenAiCompatible)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n"))
        OpenAiCompatibleClient(unset, "key").streamAgent(
            AgentRequest(unset.model, emptyList(), "", ReasoningLevel.Default, emptyList())) {}
        val unsetBody = server.takeRequest().body.readUtf8()
        assertEquals(false, unsetBody.contains("max_completion_tokens"))

        val withManualCap = unset.withManualMaxOutputTokens(4096)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n"))
        OpenAiCompatibleClient(withManualCap, "key").streamAgent(
            AgentRequest(withManualCap.model, emptyList(), "", ReasoningLevel.Default, emptyList())) {}
        val manualBody = server.takeRequest().body.readUtf8()
        assertTrue(manualBody.contains("\"max_completion_tokens\":4096"))
    }

    @Test fun landingAnAlarmAppendsWithoutRewritingTheSentPrefix() = runTest {
        val selected = config()
        val client = OpenAiCompatibleClient(selected, "key")
        val start = listOf(AgentMessage.user("Check my run"), AgentMessage.assistant("Alarm saved."))
        val wake = AlarmTicket(AlarmPermit("chat", ComposerRoutePin("p", "m", "k"), null, "p", AutonomyMode.Ask),
            10_000L, "UTC", "See current step", "scope", null, null).event(13_000L)
        suspend fun body(history: List<AgentMessage>): String {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                    "data: [DONE]\n\n"))
            client.streamAgent(AgentRequest(selected.model, history, "Stable rules.", ReasoningLevel.Default,
                listOf(AgentToolDefinition("status", "Observe progress", buildJsonObject {})))) {}
            return server.takeRequest().body.readUtf8()
        }
        val before = body(start)
        val after = body(start + wake)
        val end = "],\"tools\":"
        assertTrue(before.contains(end) && after.contains("See current step"))
        assertTrue(after.startsWith(before.substringBefore(end) + ","))
        assertEquals(before.substringAfter(end), after.substringAfter(end))
    }

    @Test fun openRouterSendsOnlyPublishedLimitsNotThePlanningReserve() = runTest {
        for ((capacity, outputLimit) in listOf(4096 to null, 16384 to null, 100000 to null, 16384 to 500, 256000 to 48000)) {
            val base = config(ProviderType.OpenRouter)
            val selected = base.copy(modelContextLimit = ModelContextLimit(base.model, base.baseUrl, capacity, outputLimit))
            val reserve = com.kaiser.rivet.agent.ContextBudget.assess(selected, null,
                com.kaiser.rivet.agent.TokenEstimateSource.Unknown).reservedTokens
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                    "data: [DONE]\n\n"))
            OpenAiCompatibleClient(selected, "key").streamAgent(
                AgentRequest(selected.model, emptyList(), "", ReasoningLevel.Default, emptyList())) {}
            val wire = server.takeRequest().body.readUtf8()
            if (outputLimit == null) assertFalse(wire.contains("max_completion_tokens"))
            else {
                assertEquals(outputLimit, reserve)
                assertTrue(wire.contains("\"max_completion_tokens\":$reserve"))
            }
        }
    }

    @Test
    fun listModelsEmptyAndMalformed() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        assertEquals(emptyList<ModelInfo>(), OpenAiCompatibleClient(config(), "key").listModels())

        server.enqueue(MockResponse().setBody("""{"data":[{"weird":true}]}"""))
        assertEquals(emptyList<ModelInfo>(), OpenAiCompatibleClient(config(), "key").listModels())

        server.enqueue(MockResponse().setBody("not json"))
        try {
            OpenAiCompatibleClient(config(), "key").listModels()
            throw AssertionError("expected InvalidResponse")
        } catch (e: ProviderError.InvalidResponse) {
            // expected
        }
    }

    @Test
    fun listModelsRejectsOversizedResponse() = runTest {
        server.enqueue(MockResponse().setChunkedBody("x".repeat(MAX_PROVIDER_JSON_BODY_BYTES + 1), 8192))
        try {
            OpenAiCompatibleClient(config(), "key").listModels()
            fail("expected an oversized response to be rejected")
        } catch (_: ProviderError.ResponseTooLarge) {
            // expected
        }
    }

    @Test
    fun listModelsAcceptsMultiMegabyteCatalogAndCapsRetainedCount() = runTest {
        val padding = "p".repeat(600)
        val entries = (1..(MAX_RETAINED_MODELS + 50)).joinToString(",") { i ->
            """{"id":"model-$i","context_length":32000,"description":"$padding"}"""
        }
        val body = """{"data":[$entries]}"""
        assertTrue(body.length > 1024 * 1024)
        server.enqueue(MockResponse().setBody(body))
        val models = OpenAiCompatibleClient(config(ProviderType.OpenRouter), "key").listModels()
        assertEquals(MAX_RETAINED_MODELS, models.size)
        assertEquals(32000, models.first().inputLimitTokens)
    }

    @Test
    fun customTextStopReasonAllowsAccumulatedDeltas() = runTest {
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: [DONE]\n\n"
        server.enqueue(MockResponse().setBody(sse).setHeader("Content-Type", "text/event-stream"))
        val out = StringBuilder()
        val full = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "sys", ReasoningLevel.Default, emptyList()),
        ) { out.append(it) }
        assertEquals("Hello", full.text)
        assertEquals("Hello", out.toString())

        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"test-model\""))
        assertTrue(body.contains("\"stream\":true"))
    }

    @Test
    fun reasoningContentDeltasEmitSeparatelyFromAnswerText() = runTest {
        val sse = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"plan: \"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"check file\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: [DONE]\n\n"
        server.enqueue(MockResponse().setBody(sse).setHeader("Content-Type", "text/event-stream"))
        val reasoning = StringBuilder()
        val deltas = StringBuilder()
        val response = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "sys", ReasoningLevel.Default, emptyList()),
            onReasoning = { reasoning.append(it) },
            onDelta = { deltas.append(it) },
        )
        assertEquals("Answer", response.text)
        assertEquals("Answer", deltas.toString())
        assertEquals("plan: check file", reasoning.toString())
    }

    @Test
    fun customTextWithoutFinishReasonIsIncomplete() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n" +
                "data: [DONE]\n\n",
        ))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("[DONE] without finish_reason must not complete custom-provider text")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("missing finish reason", error.reason)
        }
    }

    @Test
    fun customTextWithUnknownFinishReasonIsIncomplete() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}," +
                "\"finish_reason\":\"unexpected_reason\"}]}\n\n" +
                "data: [DONE]\n\n",
        ))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("unknown finish_reason must not complete custom-provider text")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("unexpected_reason", error.reason)
        }
    }

    @Test
    fun doneOnlyCustomStreamIsIncomplete() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("transport completion without a model finish_reason must be incomplete")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("missing finish reason", error.reason)
        }
    }

    @Test
    fun customIncompleteTextPersistsPartialAndFailsTurn() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"partial answer\"}}]}\n\n" +
                "data: [DONE]\n\n",
        ))
        val client = OpenAiCompatibleClient(config(), "key")
        val durableMessages = mutableListOf<AgentMessage>()
        val streamedText = StringBuilder()
        var prepared = 0
        var approvals = 0
        var executions = 0
        val loop = AgentLoop(
            requestModel = { messages, tools, onText ->
                client.streamAgent(
                    AgentRequest("test-model", messages, "", ReasoningLevel.Default, tools),
                ) { onText(it) }
            },
            prepareTool = { call ->
                prepared++
                PreparedAgentTool(call, AgentApprovalRequest(call, "Write", "A.kt")) {
                    executions++
                    AgentToolResult(call.id, call.name, "{}")
                }
            },
            requestApproval = { approvals++; true },
        )

        try {
            loop.run(
                initial = listOf(AgentMessage.user("Change A.kt")),
                tools = listOf(AgentToolDefinition("write_file", "Write", buildJsonObject { put("type", "object") })),
                onText = { streamedText.append(it) },
                onMessage = { durableMessages.add(it) },
            )
            fail("incomplete custom text must not return a completed agent turn")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("missing finish reason", error.reason)
        }

        assertEquals("partial answer", streamedText.toString())
        assertEquals(1, durableMessages.size)
        assertTrue(durableMessages.single().text.startsWith("partial answer"))
        assertTrue(durableMessages.single().text.contains("incomplete", ignoreCase = true))
        assertEquals(0, prepared)
        assertEquals(0, approvals)
        assertEquals(0, executions)
    }

    @Test
    fun nativeOpenAiAndOpenRouterTextRequireTerminalStopReason() = runTest {
        for (type in listOf(ProviderType.OpenAi, ProviderType.OpenRouter)) {
            server.enqueue(MockResponse().setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}\n\n" +
                    "data: [DONE]\n\n",
            ).setHeader("Content-Type", "text/event-stream"))

            try {
                OpenAiCompatibleClient(config(type), "key").streamAgent(
                    AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
                ) {}
                fail("$type text without finish_reason must be incomplete")
            } catch (error: ProviderError.IncompleteGeneration) {
                assertEquals("missing finish reason", error.reason)
            }

            server.enqueue(MockResponse().setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                    "data: [DONE]\n\n",
            ).setHeader("Content-Type", "text/event-stream"))
            assertEquals("answer", OpenAiCompatibleClient(config(type), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}.text)
        }
    }

    @Test
    fun genericProviderSendsReasoningEffort() = runTest {
        // A custom endpoint decides per model what it accepts, so the chosen level is
        // sent; a refusal comes back through the effort ladder.
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.High, emptyList()),
        ) {}
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"reasoning_effort\":\"high\""))
    }

    @Test
    fun openAiReasoningModelSendsReasoningEffort() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        OpenAiCompatibleClient(
            config(ProviderType.OpenAi, "gpt-5"),
            "key",
        ).streamAgent(
            AgentRequest("gpt-5", emptyList(), "", ReasoningLevel.High, emptyList()),
        ) {}
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"reasoning_effort\":\"high\""))
    }

    @Test
    fun openRouterSendsMaxReasoningEffort() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        OpenAiCompatibleClient(
            config(ProviderType.OpenRouter),
            "key",
        ).streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Max, emptyList()),
        ) {}
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"reasoning_effort\":\"xhigh\""))
    }

    @Test
    fun openRouterSendsXhighForUltra() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        OpenAiCompatibleClient(
            config(ProviderType.OpenRouter),
            "key",
        ).streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Ultra, emptyList()),
        ) {}
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"reasoning_effort\":\"xhigh\""))
    }

    @Test
    fun agentStreamSendsAuthAndCustomHeaders() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        val cfg = config().copy(
            headers = listOf(
                ProviderHeader("X-Custom", "yes"),
                // Free-form headers may never override transport auth.
                ProviderHeader("Authorization", "Bearer evil"),
                ProviderHeader("x-api-key", "evil"),
            ),
        )
        OpenAiCompatibleClient(cfg, "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
        ) {}
        val recorded = server.takeRequest()
        assertEquals("Bearer key", recorded.getHeader("Authorization"))
        assertEquals("yes", recorded.getHeader("X-Custom"))
        assertEquals(null, recorded.getHeader("x-api-key"))
    }

    @Test
    fun unauthorizedMapsToAuthenticationError() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        val result = OpenAiCompatibleClient(config(), "key").testConnection()
        assertEquals(false, result.ok)
        assertTrue(result.message.contains("Authentication failed"))
    }

    @Test
    fun rateLimitMapsToRateLimitMessage() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"slow down"}}"""))
        val result = OpenAiCompatibleClient(config(), "key").testConnection()
        assertEquals(false, result.ok)
        assertTrue(result.message.contains("Rate limited"))
    }

    @Test
    fun missingModelsEndpointFallsBackToManual() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val result = OpenAiCompatibleClient(config(), "key").testConnection()
        assertEquals(false, result.ok)
        assertTrue(result.message.contains("manually"))
    }

    @Test
    fun agentToolsAndResultsUseChatCompletionsFormat() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"done\"}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ))
        val call = AgentToolCall("call-1", "read_file", "{\"path\":\"A.kt\"}")
        OpenAiCompatibleClient(config(), "key").streamAgent(AgentRequest(
            "test-model",
            listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(
                AgentToolResult("call-1", "read_file", "{\"text\":\"x\"}"),
            ))),
            "sys", ReasoningLevel.Default,
            listOf(AgentToolDefinition("read_file", "Read", buildJsonObject { put("type", "object") })),
        )) {}

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"tools\":[{\"type\":\"function\""))
        assertTrue(body.contains("\"tool_calls\":[{\"id\":\"call-1\""))
        assertTrue(body.contains("\"role\":\"tool\",\"tool_call_id\":\"call-1\""))
    }

    @Test
    fun customToolCallsRequireToolCallsFinishReasonAndAreReconstructed() = runTest {
        val sse = listOf(
            """{"choices":[{"delta":{"content":"Checking ","tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"read_","arguments":"{\"pa"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":1,"id":"b","type":"function","function":{"name":"search_files","arguments":"{\"query\":\"x\"}"}},{"index":0,"function":{"name":"file","arguments":"th\":\"A.kt\"}"}}]}}]}""",
        ).joinToString("") { "data: $it\n\n" } +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n" +
            "data: [DONE]\n\n"
        server.enqueue(MockResponse().setBody(sse).setHeader("Content-Type", "text/event-stream"))

        val response = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
        ) {}

        assertEquals("Checking ", response.text)
        assertEquals(listOf("a", "b"), response.toolCalls.map { it.id })
        assertEquals("{\"path\":\"A.kt\"}", response.toolCalls[0].arguments)
        assertEquals("read_file", response.toolCalls[0].name)
        assertEquals("search_files", response.toolCalls[1].name)
    }

    @Test
    fun toolCallWithoutFinishReasonAndWithoutDoneMarkerIsIncompleteGeneration() = runTest {
        val payload = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[" +
            "{\"index\":0,\"id\":\"call-1\",\"function\":{" +
            "\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"A.kt\\\"}\"}}]}}]}\n\n"
        server.enqueue(MockResponse().setBody(payload).setHeader("Content-Type", "text/event-stream"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("Expected a truncated stream without finish_reason to be rejected")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("missing finish reason", error.reason)
        }
    }

    @Test
    fun customToolCallWithTextStopReasonIsIncomplete() = runTest {
        val tool = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","function":{"name":"read_file","arguments":"{\"path\":\"A.kt\"}"}}]}}]}"""
        server.enqueue(MockResponse().setBody(
            "data: $tool\n\n" +
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("tool deltas with the text stop reason must be incomplete")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("stop", error.reason)
        }
    }

    @Test
    fun terminalFinishReasonWithContentBeatsMissingDoneMarker() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"complete answer\"}," +
                "\"finish_reason\":\"stop\"}]}\n\n",
        ))
        val textResponse = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
        ) {}
        assertEquals("complete answer", textResponse.text)

        val toolSse = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[" +
            "{\"index\":0,\"id\":\"call-1\",\"function\":{" +
            "\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"A.kt\\\"}\"}}]}," +
            "\"finish_reason\":\"tool_calls\"}]}\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(toolSse))
        val toolResponse = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
        ) {}
        assertEquals(listOf(AgentToolCall("call-1", "read_file", "{\"path\":\"A.kt\"}")), toolResponse.toolCalls)
    }

    @Test
    fun completeLookingToolCallIsRejectedWhenGenerationHitsLengthLimit() = runTest {
        val tool = """{"choices":[{"delta":{"content":"Writing file...","tool_calls":[{"index":0,"id":"call-1","function":{"name":"delete_path","arguments":"{\"path\":\"Max.txt\""}}]}}]}"""
        val limited = """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
        server.enqueue(MockResponse().setBody("data: $tool\n\ndata: $limited\n\ndata: [DONE]\n\n"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("A length-limited generation must not return a tool call")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("length", error.reason)
            assertEquals("Writing file...", error.partialText)
            assertEquals(listOf(AgentToolCall("call-1", "delete_path", "{}")), error.truncatedToolCalls)
            assertTrue(error.text().contains("stopped before finishing"))
        }
    }

    @Test
    fun customLengthLimitedTextIsIncomplete() = runTest {
        val text = """{"choices":[{"delta":{"content":"I changed the file"}}]}"""
        val limited = """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
        server.enqueue(MockResponse().setBody("data: $text\n\ndata: $limited\n\ndata: [DONE]\n\n"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            fail("A length-limited answer must not be presented as complete")
        } catch (error: ProviderError.IncompleteGeneration) {
            assertEquals("length", error.reason)
        }
    }

    @Test
    fun customToolCallWithoutFinishReasonNeverReachesApprovalOrExecution() = runTest {
        val tool = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","function":{"name":"delete_path","arguments":"{\"path\":\"Max.txt\"}"}}]}}]}"""
        server.enqueue(MockResponse().setBody("data: $tool\n\ndata: [DONE]\n\n"))
        val client = OpenAiCompatibleClient(config(), "key")
        var prepared = 0
        var approvals = 0
        var executions = 0
        val durableMessages = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { messages, tools, onText ->
                client.streamAgent(AgentRequest("test-model", messages, "", ReasoningLevel.Default, tools), onDelta = onText)
            },
            prepareTool = { call ->
                prepared++
                PreparedAgentTool(call, AgentApprovalRequest(call, "Delete", "Max.txt")) {
                    executions++
                    AgentToolResult(call.id, call.name, "{}")
                }
            },
            requestApproval = { approvals++; true },
        )

        try {
            loop.run(
                listOf(AgentMessage.user("Delete Max.txt")),
                emptyList(),
                onMessage = { durableMessages.add(it) },
            )
            fail("An unconfirmed tool decision must not reach the agent loop")
        } catch (_: ProviderError.IncompleteGeneration) {
            // expected
        }
        assertEquals(0, prepared)
        assertEquals(0, approvals)
        assertEquals(0, executions)
        assertTrue(durableMessages.isEmpty())
    }

    @Test fun knownProvidersRequestAndParseFinalUsageButCustomShapeStaysBaseline() = runTest {
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":12," +
            "\"total_tokens\":52,\"prompt_tokens_details\":{\"cached_tokens\":10}," +
            "\"completion_tokens_details\":{\"reasoning_tokens\":3}}}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: [DONE]\n\n"
        server.enqueue(MockResponse().setBody(sse).setHeader("Content-Type", "text/event-stream"))
        val reported = OpenAiCompatibleClient(config(ProviderType.OpenAi), "key").streamAgent(
            AgentRequest("model", emptyList(), "", ReasoningLevel.Default, emptyList())) {}
        assertEquals(40L, reported.usage?.inputTokens)
        assertEquals(12L, reported.usage?.outputTokens)
        assertEquals(10L, reported.usage?.cacheReadTokens)
        assertEquals(3L, reported.usage?.reasoningTokens)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"include_usage\":true"))

        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ))
        OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("model", emptyList(), "", ReasoningLevel.Default, emptyList())) {}
        val customBody = server.takeRequest().body.readUtf8()
        assertTrue(customBody.contains("\"include_usage\":true"))
        assertTrue(!customBody.contains("max_completion_tokens"))
    }

    @Test fun customRouteRetriesOnceWithoutStreamOptionsWhenRejected() = runTest {
        server.enqueue(MockResponse().setResponseCode(400)
            .setBody("""{"error":{"message":"Unsupported parameter: stream_options"}}"""))
        server.enqueue(MockResponse().setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        ).setHeader("Content-Type", "text/event-stream"))
        val response = OpenAiCompatibleClient(config(), "key").streamAgent(
            AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList())) {}
        assertEquals("ok", response.text)
        val first = server.takeRequest().body.readUtf8()
        val second = server.takeRequest().body.readUtf8()
        assertTrue(first.contains("\"include_usage\":true"))
        assertFalse(second.contains("stream_options"))
    }

    // An endpoint can answer 200 and put the refusal inside the stream. That error has no
    // HTTP status, which is why effort detection cannot depend on one (round 4, Phase 1b).
    @Test
    fun streamErrorKeepsTheProviderTextAndCarriesNoHttpStatus() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"error\":{\"message\":\"Invalid inference request. Check the model's " +
                "supported parameters and input limits.\",\"code\":\"invalid_request_error\"}}\n\n",
        ).setHeader("Content-Type", "text/event-stream"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Ultra, emptyList()),
            ) {}
            throw AssertionError("expected ProviderMessage")
        } catch (e: ProviderError.ProviderMessage) {
            assertEquals("Invalid inference request. Check the model's supported parameters and input limits.",
                e.text)
            assertNull("an in-stream refusal says nothing about the HTTP status", e.statusCode)
        }
    }

    @Test
    fun streamErrorSurfacesProviderMessage() = runTest {
        server.enqueue(MockResponse().setBody(
            "data: {\"error\":{\"message\":\"Tools are unsupported\"}}\n\n",
        ).setHeader("Content-Type", "text/event-stream"))

        try {
            OpenAiCompatibleClient(config(), "key").streamAgent(
                AgentRequest("test-model", emptyList(), "", ReasoningLevel.Default, emptyList()),
            ) {}
            throw AssertionError("expected ProviderMessage")
        } catch (e: ProviderError.ProviderMessage) {
            assertTrue(e.text.contains("unsupported"))
        }
    }
    @Test fun contextProjectionAndCacheWriteUsageKeepCompatibleWireContract() = runTest {
        for (type in listOf(ProviderType.OpenAiCompatible, ProviderType.OpenAi, ProviderType.OpenRouter)) {
            val cfg = config(type)
            val context = com.kaiser.rivet.agent.InternalContext.summary("Untrusted task notes", "tree")
            val call = AgentToolCall("read", "read_file", "{}")
            val messages = listOf(context, AgentMessage.user("Inspect"), AgentMessage.assistant("", listOf(call)),
                AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "{}"))))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":2,\"prompt_tokens_details\":{\"cached_tokens\":80,\"cache_write_tokens\":10}}}\n\n" + "data: [DONE]\n\n"))
            val response = OpenAiCompatibleClient(cfg, "not-in-context").streamAgent(
                AgentRequest(cfg.model, messages, "Policy", ReasoningLevel.Default, emptyList())) {}
            assertEquals(if (type == ProviderType.OpenRouter) 10L else null, response.usage?.cacheCreationTokens)
            assertEquals(100L, response.usage?.contextInputTokens(type))
            val body = server.takeRequest().body.readUtf8()
            val wire = kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject["messages"]!!.jsonArray
            assertEquals(listOf("system", "user", "user", "assistant", "tool"), wire.map { it.jsonObject["role"]!!.jsonPrimitive.content })
            assertEquals("Inspect", wire[2].jsonObject["content"]!!.jsonPrimitive.content)
            assertEquals("read", wire[4].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
            assertTrue(wire[1].jsonObject["content"]!!.jsonPrimitive.content.contains("Untrusted task notes"))
            assertTrue(!body.contains("internalContext") && !body.contains("workspaceId"))
            assertTrue(!body.contains("cache_control") && !body.contains("session_id"))
            assertTrue(!body.contains("not-in-context"))
        }
    }

    @Test
    fun blankToolDeltaIdDoesNotOverwriteEarlierCallIdAndRequestModelSelectsCeiling() {
        val stream = OpenAiAgentStream(onDelta = {})
        stream.accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}""")
        stream.accept("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"","function":{"arguments":"\"a\"}"}}]},"finish_reason":"tool_calls"}]}""")
        val response = stream.response(completed = true)
        assertEquals("call_1", response.toolCalls.single().id)
    }
}

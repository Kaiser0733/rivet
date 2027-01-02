package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProviderOffMainSerializationTest {
    private class ThreadTrackingList<T>(
        private val delegate: List<T>,
        private val onElementRead: (Thread) -> Unit,
    ) : AbstractList<T>() {
        override val size: Int get() = delegate.size

        override fun get(index: Int): T {
            onElementRead(Thread.currentThread())
            return delegate[index]
        }
    }

    @Before fun setUp() {
        providerTraffic.reset()
    }

    @After fun tearDown() {
        providerTraffic.reset()
    }

    private fun fixture(block: suspend (MockWebServer, String) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val baseUrl = server.url("/v1").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
            withTimeout(10_000) { block(server, baseUrl) }
        }
    }

    private suspend fun <T> onDedicatedCallerThread(block: suspend (Thread) -> T): T =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "rivet-test-main") }
            .asCoroutineDispatcher()
            .use { caller ->
                withContext(caller) {
                    block(Thread.currentThread())
                }
            }

    private fun sampleMessages(): List<AgentMessage> = listOf(
        AgentMessage.user("Inspect the workspace " + "a".repeat(2_000)),
        AgentMessage.assistant(
            text = "Reading the file now.",
            toolCalls = listOf(AgentToolCall("call_1", "read_file", """{"path":"src/App.kt"}""")),
        ),
        AgentMessage.tools(
            listOf(AgentToolResult("call_1", "read_file", """{"content":"${"b".repeat(2_000)}"}""")),
        ),
        AgentMessage.user("Summarize what changed."),
    )

    private fun sampleTools(): List<AgentToolDefinition> = listOf(
        AgentToolDefinition(
            name = "read_file",
            description = "Read a text file from the workspace.",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("path", buildJsonObject { put("type", "string") })
                })
            },
        ),
        AgentToolDefinition(
            name = "search_files",
            description = "Search files by query.",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("query", buildJsonObject { put("type", "string") })
                })
            },
        ),
    )

    private fun sse(vararg frames: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(frames.joinToString("") { "data: $it\n\n" })

    private fun openAiOk() = sse(
        """{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":5,"total_tokens":105}}""",
        "[DONE]",
    )

    private fun anthropicOk() = sse(
        """{"type":"message_start","message":{"usage":{"input_tokens":100,"output_tokens":0}}}""",
        """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""",
        """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5}}""",
        """{"type":"message_stop"}""",
    )

    private fun geminiOk() = sse(
        """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":5,"totalTokenCount":105}}""",
    )

    private fun responsesOk() = sse(
        """{"type":"response.output_text.delta","delta":"ok"}""",
        """{"type":"response.completed","response":{"usage":{"input_tokens":100,"output_tokens":5,"total_tokens":105}}}""",
    )

    private fun expectedOpenAiBody(
        config: ProviderConfig,
        request: AgentRequest,
        includeStreamOptions: Boolean,
    ): JsonObject = buildJsonObject {
        put("model", request.model)
        put("stream", true)
        if (includeStreamOptions) {
            put("stream_options", buildJsonObject { put("include_usage", true) })
        }
        put("messages", buildJsonArray {
            if (request.system.isNotEmpty()) {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", request.system)
                })
            }
            request.messages.forEach { message ->
                openAiMessages(
                    message,
                    emptyMap(),
                    request.replayReasoning,
                    reasoningProvider(config.type, request.model, config.baseUrl),
                    request.model,
                ).forEach(::add)
            }
        })
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.parameters)
                        })
                    })
                }
            })
        }
    }

    private fun expectedGeminiBody(request: AgentRequest): JsonObject = buildJsonObject {
        put("contents", buildJsonArray {
            request.messages.forEach { message ->
                add(geminiMessage(message, emptyMap(), emptyMap(), request.replayReasoning, request.model))
            }
        })
        if (request.system.isNotEmpty()) {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", request.system) })
                })
            })
        }
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        request.tools.forEach { tool ->
                            add(buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parametersJsonSchema", tool.parameters)
                            })
                        }
                    })
                })
            })
        }
    }

    private fun expectedResponsesBody(request: AgentRequest): JsonObject = buildJsonObject {
        put("model", request.model)
        if (request.system.isNotEmpty()) put("instructions", request.system)
        put("store", false)
        put("stream", true)
        put("input", buildJsonArray {
            request.messages.forEach { message ->
                responsesInputItems(message, emptyMap()).forEach(::add)
            }
        })
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { tool ->
                    add(buildJsonObject {
                        put("type", "function")
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.parameters)
                    })
                }
            })
        }
    }

    @Test fun openAiCompatibleSerializesRequestOffCallerThreadWithIdenticalWireBytes() = fixture { server, baseUrl ->
        val config = ProviderConfig("oa-offmain", ProviderType.OpenAiCompatible, "Test", baseUrl, "fixture-model")
        val plain = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        server.enqueue(openAiOk())

        val reply = onDedicatedCallerThread { callerThread ->
            val record: (Thread) -> Unit = { thread ->
                if (thread === callerThread) callerReads.incrementAndGet() else workerReads.incrementAndGet()
            }
            val tracked = plain.copy(
                messages = ThreadTrackingList(plain.messages, record),
                tools = ThreadTrackingList(plain.tools, record),
            )
            OpenAiCompatibleClient(config, "key").streamAgent(tracked) {}
        }

        assertEquals("ok", reply.text)
        assertTrue("expected worker-thread serialization reads", workerReads.get() > 0)
        assertEquals("OpenAI request serialization must not run on caller thread", 0, callerReads.get())
        val expected = plain.wireBody(expectedOpenAiBody(config, plain, includeStreamOptions = true)).toString()
            .toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, server.takeRequest().body.readByteArray())
    }

    @Test fun openAiStreamOptionsFallbackSerializesOffCallerThreadAndKeepsExactBody() = fixture { server, _ ->
        val uniqueUrl = server.url("/v1-fallback-offmain").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
        val config = ProviderConfig("oa-fallback", ProviderType.OpenAiCompatible, "Test", uniqueUrl, "fixture-model")
        val plain = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unsupported parameter: stream_options"}}"""))
        server.enqueue(openAiOk())

        val reply = onDedicatedCallerThread { callerThread ->
            val record: (Thread) -> Unit = { thread ->
                if (thread === callerThread) callerReads.incrementAndGet() else workerReads.incrementAndGet()
            }
            val tracked = plain.copy(
                messages = ThreadTrackingList(plain.messages, record),
                tools = ThreadTrackingList(plain.tools, record),
            )
            OpenAiCompatibleClient(config, "key").streamAgent(tracked) {}
        }

        assertEquals("ok", reply.text)
        assertEquals(2, server.requestCount)
        assertTrue(workerReads.get() > 0)
        assertEquals("initial and stream_options retry serialization must stay off caller thread", 0, callerReads.get())
        val first = server.takeRequest().body.readByteArray()
        val second = server.takeRequest().body.readByteArray()
        assertArrayEquals(
            plain.wireBody(expectedOpenAiBody(config, plain, includeStreamOptions = true)).toString().toByteArray(Charsets.UTF_8),
            first,
        )
        assertArrayEquals(
            plain.wireBody(expectedOpenAiBody(config, plain, includeStreamOptions = false)).toString().toByteArray(Charsets.UTF_8),
            second,
        )
    }

    @Test fun anthropicSerializesRequestOffCallerThreadWithIdenticalWireBytes() = fixture { server, baseUrl ->
        val config = ProviderConfig("anth-offmain", ProviderType.Anthropic, "Test", baseUrl, "claude-fixture")
        val client = AnthropicClient(config, "key")
        val plain = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        server.enqueue(anthropicOk())

        val reply = onDedicatedCallerThread { callerThread ->
            val record: (Thread) -> Unit = { thread ->
                if (thread === callerThread) callerReads.incrementAndGet() else workerReads.incrementAndGet()
            }
            val tracked = plain.copy(
                messages = ThreadTrackingList(plain.messages, record),
                tools = ThreadTrackingList(plain.tools, record),
            )
            client.streamAgent(tracked) {}
        }

        assertEquals("ok", reply.text)
        assertTrue(workerReads.get() > 0)
        assertEquals("Anthropic request serialization must not run on caller thread", 0, callerReads.get())
        val expected = plain.wireBody(client.requestBody(plain)).toString().toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, server.takeRequest().body.readByteArray())
    }

    @Test fun geminiSerializesRequestOffCallerThreadWithIdenticalWireBytes() = fixture { server, baseUrl ->
        val config = ProviderConfig("gem-offmain", ProviderType.Gemini, "Test", baseUrl, "fixture-model")
        val plain = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        server.enqueue(geminiOk())

        val reply = onDedicatedCallerThread { callerThread ->
            val record: (Thread) -> Unit = { thread ->
                if (thread === callerThread) callerReads.incrementAndGet() else workerReads.incrementAndGet()
            }
            val tracked = plain.copy(
                messages = ThreadTrackingList(plain.messages, record),
                tools = ThreadTrackingList(plain.tools, record),
            )
            GeminiClient(config, "key").streamAgent(tracked) {}
        }

        assertEquals("ok", reply.text)
        assertTrue(workerReads.get() > 0)
        assertEquals("Gemini request serialization must not run on caller thread", 0, callerReads.get())
        val expected = plain.wireBody(expectedGeminiBody(plain), "contents").toString().toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, server.takeRequest().body.readByteArray())
    }

    @Test fun chatGptPlanSerializesRequestOffCallerThreadWithIdenticalWireBytes() = fixture { server, baseUrl ->
        val config = ProviderConfig("plan-offmain", ProviderType.ChatGptPlan, "Test", baseUrl, "fixture-model")
        val plain = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        server.enqueue(responsesOk())

        val reply = onDedicatedCallerThread { callerThread ->
            val record: (Thread) -> Unit = { thread ->
                if (thread === callerThread) callerReads.incrementAndGet() else workerReads.incrementAndGet()
            }
            val tracked = plain.copy(
                messages = ThreadTrackingList(plain.messages, record),
                tools = ThreadTrackingList(plain.tools, record),
            )
            ChatGptPlanClient(config, "token").streamAgent(tracked) {}
        }

        assertEquals("ok", reply.text)
        assertTrue(workerReads.get() > 0)
        assertEquals("ChatGptPlan request serialization must not run on caller thread", 0, callerReads.get())
        val expected = expectedResponsesBody(plain).toString().toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, server.takeRequest().body.readByteArray())
    }

    @Test fun dispatchGuardsSurviveSerializationRevocationCancellationAndSingleReply() = fixture { server, baseUrl ->
        val receipts = mutableListOf<ProviderAttemptReceipt>()
        val scope = ProviderAttemptScope(AttemptOwner.Coordinator) { _, _ -> AttemptSink { receipts += it } }
        val config = ProviderConfig("guards", ProviderType.OpenAiCompatible, "Test", baseUrl, "fixture-model")
        val baseRequest = AgentRequest(config.model, sampleMessages(), "Stable system prefix", ReasoningLevel.Default, sampleTools())

        // 1. Revocation while building the wire request must still stop dispatch before HTTP.
        val live = AtomicBoolean(true)
        val scopedClient = OpenAiCompatibleClient(config, "key").tracking(scope)
            .inActionScope(ActionAuthority({ live.get() }, { live.get() }))
        val revokedDuringBuild = baseRequest.copy(
            tools = ThreadTrackingList(baseRequest.tools) { live.set(false) },
        )
        server.enqueue(openAiOk())
        val refusal = onDedicatedCallerThread {
            runCatching { scopedClient.streamAgent(revokedDuringBuild) {} }.exceptionOrNull()
        }
        assertTrue("revocation during serialization must block dispatch: $refusal", refusal is ActionNoLongerAuthorized)
        assertEquals("workspace_changed", (refusal as ActionNoLongerAuthorized).code)
        assertEquals(0, server.requestCount)
        assertTrue("no HTTP post may be recorded on revoked dispatch", receipts.all { it.posts == 0 })

        // 2. Cancellation during serialization must stop before any HTTP request is sent.
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pausedOnce = AtomicBoolean(false)
        val pausingRequest = baseRequest.copy(
            tools = ThreadTrackingList(baseRequest.tools) {
                if (pausedOnce.compareAndSet(false, true)) {
                    entered.countDown()
                    release.await(3, TimeUnit.SECONDS)
                }
            },
        )
        val cancelledResult = onDedicatedCallerThread {
            kotlinx.coroutines.coroutineScope {
                val client = OpenAiCompatibleClient(config, "key").tracking(scope)
                val job = launch {
                    client.streamAgent(pausingRequest) {}
                }
                val canceller = launch(Dispatchers.Default) {
                    try {
                        assertTrue(entered.await(3, TimeUnit.SECONDS))
                        job.cancel()
                    } finally {
                        release.countDown()
                    }
                }
                canceller.join()
                job.join()
                job.isCancelled
            }
        }
        assertTrue("job should cancel cleanly during serialization", cancelledResult)
        assertEquals(0, server.requestCount)

        // 3. SingleReply and ProviderAttemptScope still govern transmission across off-main hops.
        onDedicatedCallerThread {
            val client = OpenAiCompatibleClient(config, "key").tracking(scope)
            withContext(SingleReply(4096)) {
                assertEquals("ok", client.streamAgent(baseRequest) {}.text)
                val second = runCatching { client.streamAgent(baseRequest) {} }.exceptionOrNull()
                assertTrue("second send in SingleReply must fail: $second", second is IllegalStateException)
            }
        }
        assertEquals(1, server.requestCount)
        val sent = receipts.single { it.posts == 1 }
        assertEquals(200, sent.status)
        assertTrue("blocked follow-up must not record a second post", receipts.count { it.posts > 0 } == 1)
    }
}

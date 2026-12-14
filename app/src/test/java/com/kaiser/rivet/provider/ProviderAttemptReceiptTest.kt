package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ActionDispatch
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.MediaInput
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProviderAttemptReceiptTest {
    @get:Rule val files = TemporaryFolder()
    private val receipts = mutableListOf<ProviderAttemptReceipt>()
    private val tags = mutableListOf<Pair<AttemptOwner, RequestPurpose>>()
    private val prompt = AgentRequest("fixture", listOf(AgentMessage.user("Ping")), "",
        ReasoningLevel.Default, emptyList())

    private fun scope(owner: AttemptOwner = AttemptOwner.Coordinator) = ProviderAttemptScope(owner) { actor, purpose ->
        tags += actor to purpose
        AttemptSink { receipts += it }
    }

    private fun fixture(block: suspend (MockWebServer, ProviderConfig) -> Unit) = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = server.url("/v1").newBuilder().host("127.0.0.1").build().toString()
            val gateway = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Local fixture", url, prompt.model)
            withTimeout(10_000) { block(server, gateway) }
        }
    }

    private fun events(vararg frames: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(frames.joinToString("") { "data: $it\n\n" })

    private val chat = """{"choices":[{"delta":{"content":"Hi"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"prompt_tokens_details":{"cached_tokens":10}}}"""
    private val answer = """{"type":"response.output_text.delta","delta":"Hi"}"""
    private val terminal = """{"type":"response.completed","response":{"usage":{"input_tokens":20,"input_tokens_details":{"cached_tokens":10}}}}"""

    @Test fun everyAdapterCountsActualPostsAndDoesNotTrustCustomEndpoints() = fixture { server, gateway ->
        for (type in ProviderType.entries - ProviderType.Local) {
            val client = providerClient(gateway.copy(type = type), "fixture").tracking(scope())
            server.enqueue(when (type) {
                ProviderType.ChatGptPlan -> events(answer, terminal)
                ProviderType.Gemini -> events("""{"candidates":[{"content":{"parts":[{"text":"Hi"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":20,"cachedContentTokenCount":10}}""")
                ProviderType.Anthropic -> events(
                    """{"type":"message_start","message":{"usage":{"input_tokens":10,"cache_creation_input_tokens":0,"cache_read_input_tokens":10}}}""",
                    """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi"}}""",
                    """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
                    """{"type":"message_stop"}""",
                )
                else -> events(chat, "[DONE]")
            })
            assertEquals(type.name, "Hi", client.streamAgent(prompt) {}.text)
            assertEquals("POST", server.takeRequest().method)
            assertEquals(server.requestCount, receipts.size)
            assertEquals(1, receipts.last().posts)
            assertEquals(200, receipts.last().status)
            assertEquals(CacheOutcome.Unsupported, receipts.last().observation?.outcome)
        }
    }

    @Test fun nativePlanStillCountsAndRetryHasItsOwnAttempt() = fixture { server, gateway ->
        val original = http.interceptors
        val field = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
        val reroute = Interceptor { chain ->
            val url = gateway.baseUrl + "/responses"
            chain.proceed(chain.request().newBuilder().url(url).removeHeader("Authorization").build())
        }
        try {
            field.set(http, listOf(reroute) + original)
            check(http.interceptors.first() === reroute)
            val config = gateway.copy(type = ProviderType.ChatGptPlan, baseUrl = "https://api.openai.com/v1")
            val legacy = mutableListOf<PlanReceipt>()
            val client = ChatGptPlanClient(config, "fixture").observing { legacy += it }.tracking(scope())
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(events(answer, terminal))
            assertTrue(runCatching { client.streamAgent(prompt) {} }.exceptionOrNull() is ProviderError)
            withContext(ModelRetry) { client.streamAgent(prompt) {} }
            assertEquals(2, server.requestCount)
            assertEquals(listOf(429, 200), receipts.map { it.status })
            assertEquals(listOf(1, 1), legacy.map { it.posts })
            assertEquals(listOf(1, 0), legacy.map { it.rejected })
            assertEquals(listOf(0, 1), legacy.map { it.retries })
            assertEquals(10L, legacy.last().usage?.cacheReadTokens)
            assertEquals(CacheOutcome.Unsupported, receipts.last().observation?.outcome)
        } finally { field.set(http, original) }
    }

    @Test fun failedConnectionBeforeHeadersIsNotAPost() = fixture { server, gateway ->
        val original = http.interceptors
        val field = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
        val reject = Interceptor { throw UnknownHostException("fixture") }
        try {
            field.set(http, listOf(reject) + original)
            val client = providerClient(gateway, "fixture").tracking(scope())
            assertTrue(runCatching { client.streamAgent(prompt) {} }.exceptionOrNull() is ProviderError.Network)
            assertEquals(0, server.requestCount)
            assertEquals(0, receipts.single().posts)
            assertNull(receipts.single().status)
        } finally { field.set(http, original) }
    }

    @Test fun oneShotClaimAndPreflightStillPrecedeTransmission() = fixture { server, gateway ->
        val client = providerClient(gateway, "fixture").tracking(scope())
        server.enqueue(events(chat, "[DONE]"))
        val refusal = runCatching {
            withContext(ActionDispatch { "revoked" }) { client.streamAgent(prompt) {} }
        }
        assertTrue(refusal.exceptionOrNull() is ActionNoLongerAuthorized)
        withContext(SingleReply(4096)) {
            client.streamAgent(prompt) {}
            assertTrue(runCatching { client.streamAgent(prompt) {} }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(listOf(0, 1, 0), receipts.map { it.posts })
        assertEquals(1, server.requestCount)
    }

    @Test fun cancellationAfterHeadersClosesOnePendingAttemptWithoutTrustingUsage() = fixture { server, gateway ->
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val client = providerClient(gateway, "fixture").tracking(scope())
        val job = kotlinx.coroutines.coroutineScope {
            val call = launch(Dispatchers.IO) { client.streamAgent(prompt) {} }
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            call.cancelAndJoin()
            call
        }
        assertTrue(job.isCancelled)
        assertEquals(1, server.requestCount)
        assertEquals(1, receipts.single().posts)
        assertNull(receipts.single().status)
        assertNull(receipts.single().observation?.inputTokens)
    }

    @Test fun deadlineAndBrokenObserversNeverReplayOrReplaceAnAnswer() = fixture { server, gateway ->
        val client = providerClient(gateway, "fixture")
        val sinks = listOf(
            ProviderAttemptScope(AttemptOwner.Coordinator) { _, _ -> error("opening failed") },
            ProviderAttemptScope(AttemptOwner.Coordinator) { _, _ -> AttemptSink { error("closing failed") } },
            ProviderAttemptScope(AttemptOwner.Coordinator) { _, _ -> AttemptSink { delay(30_000) } },
        )
        for (sink in sinks) {
            server.enqueue(events(chat, "[DONE]"))
            assertEquals("Hi", client.tracking(sink).streamAgent(prompt) {}.text)
        }
        assertEquals(sinks.size, server.requestCount)
    }

    @Test fun sessionScopeIsBoundToTheCopyAndNeverProbesModels() = fixture { server, gateway ->
        val original = providerClient(gateway, "fixture")
        val worker = original.tracking(scope(AttemptOwner.Worker))
        val title = original.tracking(scope(AttemptOwner.Title))
        val alarm = original.tracking(scope(AttemptOwner.Alarm))
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        worker.listModels()
        assertTrue(tags.isEmpty())
        for ((client, purpose) in listOf(
            original to RequestPurpose.Conversation,
            worker to RequestPurpose.Archive,
            worker to RequestPurpose.Compaction,
            title to RequestPurpose.Conversation,
            alarm to RequestPurpose.Conversation,
        )) {
            server.enqueue(events(chat, "[DONE]"))
            client.streamAgent(prompt.copy(purpose = purpose)) {}
        }
        assertEquals(listOf(
            AttemptOwner.Worker to RequestPurpose.Archive, AttemptOwner.Worker to RequestPurpose.Compaction,
            AttemptOwner.Title to RequestPurpose.Conversation, AttemptOwner.Alarm to RequestPurpose.Conversation,
        ), tags)
        assertEquals(4, receipts.size)
        assertEquals(6, server.requestCount)
    }

    @Test fun geminiFallbackAccountsForBothExchangesWithoutChangingLearning() = fixture { server, gateway ->
        val config = gateway.copy(type = ProviderType.Gemini, model = "gemini-2.5-pro-preview-fixture")
        val pdf = files.newFile("attachment.dat").apply { writeText("%PDF-1.7") }
        val input = MediaInput(InputModality.Pdf, pdf.absolutePath, "application/pdf")
        val request = prompt.copy(model = config.model,
            messages = listOf(AgentMessage.user("Review").copy(mediaInputs = listOf(input))))
        val original = GeminiClient(config, "fixture")
        val learned = mutableListOf<Pair<InputModality, Boolean>>()
        original.onInputObserved = { _, modality, accepted, _ -> learned += modality to accepted }
        server.enqueue(MockResponse().setResponseCode(400)
            .setBody("""{"error":{"message":"PDF input is unsupported by this model"}}"""))
        server.enqueue(events("""{"candidates":[{"content":{"parts":[{"text":"Hi"}]},"finishReason":"STOP"}]}"""))
        assertTrue(original.tracking(scope()).streamAgent(request) {}.text.endsWith("Hi"))
        assertEquals(2, server.requestCount)
        assertEquals(listOf(400, 200), receipts.map { it.status })
        assertEquals(listOf(InputModality.Pdf to false), learned)
    }

    @Test fun truncatedSseWithTextDoesNotCertifyCacheAndStillReturnsTheText() = fixture { server, gateway ->
        server.enqueue(events(chat))
        val client = providerClient(gateway, "fixture").tracking(scope())
        assertEquals("Hi", client.streamAgent(prompt) {}.text)
        assertEquals(1, server.requestCount)
        assertEquals(CacheOutcome.Interrupted, receipts.single().observation?.outcome)
    }

    @Test fun decodedFramesReachAllFourAccumulatorsWithoutExtraParsing() {
        fun verify(route: CacheRoute, feed: (AttemptFacts) -> Unit) {
            val facts = AttemptFacts(route)
            feed(facts)
            val result = requireNotNull(facts.finish(true))
            assertEquals(route.name, CacheOutcome.Complete, result.outcome)
            assertEquals(route.name, 20L, result.inputTokens)
            assertEquals(route.name, 10L, result.cacheReadTokens)
            assertNull(facts.finish(true))
        }
        verify(CacheRoute.OpenAiChat) { facts ->
            OpenAiAgentStream(onDelta = {}).apply { this.facts = facts; accept(chat) }
        }
        verify(CacheRoute.OpenAiResponses) { facts ->
            ResponsesAgentStream(onDelta = {}).apply { this.facts = facts; accept(this@ProviderAttemptReceiptTest.terminal) }
        }
        verify(CacheRoute.Anthropic) { facts ->
            AnthropicAgentStream(onDelta = {}).apply {
                this.facts = facts
                accept("""{"type":"message_start","message":{"usage":{"input_tokens":9,"cache_read_input_tokens":10,"cache_creation_input_tokens":1}}}""")
                accept("""{"type":"message_delta","usage":{"output_tokens":1}}""")
            }
        }
        verify(CacheRoute.Gemini) { facts ->
            GeminiAgentStream(onDelta = {}).apply {
                this.facts = facts
                accept("""{"usageMetadata":{"promptTokenCount":20,"cachedContentTokenCount":10,"toolUsePromptTokenCount":0}}""")
            }
        }
    }

    @Test fun oneTerminalCannotCertifyTwoExchangesOrALostTail() {
        val request = Request.Builder().url("http://127.0.0.1/").post("{}".toRequestBody()).build()
        val call = http.newCall(request)
        val response = Response.Builder().request(request).code(200).message("OK").protocol(Protocol.HTTP_1_1).build()
        fun receipt(headers: Int, ended: Boolean, complete: Boolean = true): ProviderAttemptReceipt {
            val exchanges = PlanExchanges()
            exchanges.callStart(call)
            repeat(headers) {
                exchanges.requestHeadersStart(call)
                exchanges.responseHeadersEnd(call, response)
            }
            if (ended) exchanges.callEnd(call)
            val facts = AttemptFacts(CacheRoute.OpenAiChat)
            facts.accept(requireNotNull(parseJsonObject(chat)))
            if (!complete) facts.markInterrupted()
            return exchanges.attemptReceipt(facts, true)
        }
        assertEquals(0, receipt(0, true).posts)
        assertEquals(-1, receipt(0, false).posts)
        assertEquals(10L, receipt(1, true).observation?.cacheReadTokens)
        assertEquals(CacheOutcome.Interrupted, receipt(1, true, complete = false).observation?.outcome)
        val ambiguous = receipt(2, true)
        assertEquals(2, ambiguous.posts)
        assertNull(ambiguous.status)
        assertNull(ambiguous.observation?.inputTokens)
    }
}

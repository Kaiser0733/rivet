package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS

/** Real SSE sockets; small injected idle periods instead of four minutes of sleeping. */
class ThinkingIdleJiTTest {
    private fun stream() = MockResponse().setHeader("Content-Type", "text/event-stream")
    private fun post(server: MockWebServer) = Request.Builder()
        .url(server.url("/v1/chat/completions")).post("{}".toRequestBody()).build()

    private fun idle(response: MockResponse) = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response)
            server.start()
            val problem = withTimeoutOrNull(1_500) {
                runCatching { OkHttpClient().sse(post(server), progressDeadlineMs = 250) {} }
                    .exceptionOrNull()
            }
            assertTrue("The silent request must end with an idle failure, not hang: $problem",
                problem is ProviderError.Timeout)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun progressingStreamHasAnIdleWatchdogNotATenMinuteLifetime() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(stream().setBody("data: [DONE]\n"))
            server.start()
            val lifetime = java.util.concurrent.atomic.AtomicLong(-1)
            val client = http.newBuilder().addInterceptor { chain ->
                lifetime.set(chain.call().timeout().timeoutNanos())
                chain.proceed(chain.request())
            }.build()
            client.sse(post(server)) {}
            assertEquals(0L, lifetime.get())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun thinkingWithoutResponseHeadersExpires() =
        idle(stream().setBody("data: [DONE]\n").setHeadersDelay(2, SECONDS))

    @Test fun aStalledUnterminatedLineEndsOnTheIdleReadTimeout() = runBlocking {
        val bytes = "data: {\"delta\":1}\n\ndata: {"
        MockWebServer().use { server ->
            server.enqueue(stream().setBody(bytes + "}\n\ndata: [DONE]\n")
                .throttleBody(bytes.length.toLong(), 2, SECONDS))
            server.start()
            val problem = withTimeoutOrNull(1_500) {
                runCatching {
                    OkHttpClient.Builder().readTimeout(250, MILLISECONDS).build().sse(post(server)) {}
                }.exceptionOrNull()
            }
            assertTrue("The stalled body must end on the idle read timeout, not hang: $problem",
                problem is ProviderError.Timeout ||
                    (problem is ProviderError.Network && problem.reason == "connection_lost"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun anOrdinaryStreamPostIsNeverReplayedByTheHttpStack() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(stream().setBody("data: [DONE]\n"))
            server.start()
            val problem = runCatching { OkHttpClient().sse(post(server)) {} }.exceptionOrNull()
            assertEquals("A provider POST may already have been accepted", 1, server.requestCount)
            assertTrue(problem is ProviderError.Server)
        }
    }

    @Test fun liveMetadataAndBlankDeltaBytesAreNotADeadSocket() = runBlocking {
        val parser = OpenAiAgentStream(onDelta = {})
        val frames = listOf("""{"choices":[]}""", """{"choices":[{"delta":{"role":"assistant"}}]}""",
            """{"choices":[{"delta":{"reasoning_content":"","content":" "}}]}""")
        MockWebServer().use { server ->
            server.enqueue(stream()
                .setBody(frames.joinToString("") { "data: $it\n" } + "data: [DONE]\n")
                .throttleBody(16, 40, MILLISECONDS))
            server.start()
            val completed = OkHttpClient().sseWithProgress(post(server), progressDeadlineMs = 100,
                onEvent = parser::acceptProgress)
            assertTrue("bytes from a live stream must not be killed by the header deadline", completed)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun replyReasoningAndToolFragmentsAllCountAsProgress() {
        val parser = OpenAiAgentStream(onDelta = {})
        fun delta(value: String) = parser.acceptProgress("""{"choices":[{"delta":$value}]}""")
        assertTrue(delta("""{"reasoning_content":"checking"}"""))
        assertTrue(delta("""{"content":"OK"}"""))
        assertTrue(delta("""{"tool_calls":[{"index":0,"function":{"name":"run_command"}}]}"""))
        assertTrue(delta("""{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]}"""))
    }

    @Test fun cancellationStillStopsTheCallWithoutAnIdleFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(stream().setBody("data: [DONE]\n").setBodyDelay(500, MILLISECONDS))
            server.start()
            val request = async(kotlinx.coroutines.Dispatchers.IO) {
                OkHttpClient().sse(post(server), progressDeadlineMs = 2_000) {}
            }
            checkNotNull(server.takeRequest(5, SECONDS))
            request.cancel(CancellationException("Stop"))
            assertTrue(runCatching { request.await() }.exceptionOrNull() is CancellationException)
            assertEquals(1, server.requestCount)
        }
    }

    private suspend fun noReplay(failure: ProviderError) {
        var posts = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (++posts == 1) throw failure
                AgentResponse(text = "Duplicate")
            },
            prepareTool = { error("No tool expected") },
            requestApproval = { error("No approval expected") },
        )
        val caught = runCatching { loop.run(listOf(AgentMessage.user("Say OK.")), emptyList()) }.exceptionOrNull()
        assertEquals("An uncertain request must not silently start again", 1, posts)
        assertEquals(failure, caught)
    }

    @Test fun silenceDoesNotRestartTheChatTurn() = runTest {
        noReplay(ProviderError.Timeout("progress"))
        noReplay(ProviderError.Timeout("socket"))
    }

    @Test fun aDroppedResponseDoesNotRestartTheChatTurn() = runTest {
        noReplay(ProviderError.Network("reset"))
    }
}

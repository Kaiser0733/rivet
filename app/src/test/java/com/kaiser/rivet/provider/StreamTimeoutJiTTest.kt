package com.kaiser.rivet.provider

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS

class StreamTimeoutJiTTest {
    private fun post(server: MockWebServer) = Request.Builder()
        .url(server.url("/v1/chat/completions")).post("{}".toRequestBody()).build()

    private fun eventStream() = MockResponse().setHeader("Content-Type", "text/event-stream")

    @Test fun streamingTransportHasNoTotalCallTimeout() {
        assertEquals(0, http.callTimeoutMillis)
        assertEquals(300_000, http.readTimeoutMillis)
        assertEquals(15_000, http.connectTimeoutMillis)
        assertEquals(30_000, http.writeTimeoutMillis)
    }

    @Test fun quickNonStreamingCallsKeepABoundedTotalTimeout() {
        val quick = http.quick()
        assertTrue("quick calls still need a total cap", quick.callTimeoutMillis > 0)
        assertEquals(20_000, quick.readTimeoutMillis)
        assertEquals(15_000, quick.connectTimeoutMillis)
        assertEquals(30_000, quick.writeTimeoutMillis)
    }

    @Test fun healthyStreamOutlivesAShortTotalCallCap() = runBlocking {
        MockWebServer().use { server ->
            val event = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"still thinking\"}}]}\n\n"
            server.enqueue(eventStream()
                .setBody(buildString {
                    repeat(8) { append(event) }
                    append("data: [DONE]\n\n")
                })
                .throttleBody(64, 100, MILLISECONDS))
            server.start()
            val client = http.newBuilder().callTimeout(300, MILLISECONDS).build()
            val events = mutableListOf<String>()
            val completed = client.sse(post(server)) { events += it }
            assertTrue("a streaming call must not be cut by a total call cap", completed)
            assertEquals(8, events.size)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun deadStreamStillFailsOnTheIdleReadTimeout() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(eventStream()
                .setBody("data: [DONE]\n")
                .setBodyDelay(1, SECONDS))
            server.start()
            val client = http.newBuilder().readTimeout(250, MILLISECONDS).build()
            val failure = runCatching { client.sse(post(server)) {} }.exceptionOrNull()
            assertTrue("a silent stream must still end with a provider error, got $failure",
                failure is ProviderError.Timeout ||
                    (failure is ProviderError.Network && failure.reason == "connection_lost"))
            if (failure is ProviderError.Timeout) assertEquals("socket", failure.stage)
            assertEquals(1, server.requestCount)
        }
    }

    // The model can think silently after the headers arrive; the header deadline
    // must not cut a stream whose socket is still alive.
    @Test fun silentThinkingAfterHeadersOutlivesTheProgressDeadline() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(eventStream()
                .setBody("data: [DONE]\n")
                .setBodyDelay(400, MILLISECONDS))
            server.start()
            val client = http.newBuilder().readTimeout(2, SECONDS).build()
            val completed = client.sse(post(server), progressDeadlineMs = 120) {}
            assertTrue("the header deadline must only apply before headers", completed)
            assertEquals(1, server.requestCount)
        }
    }
}

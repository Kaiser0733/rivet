package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleAttemptTest {
    @Test fun everyProviderStopsAtTheFirstRetryableServiceResponse() = runBlocking {
        for (type in ProviderType.entries - ProviderType.Local) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                server.enqueue(MockResponse().setResponseCode(400))
                val config = ProviderConfig("p", type, "fixture", server.url("/v1").toString(), "sample")
                val request = AgentRequest("sample", listOf(AgentMessage.user("hello")), "",
                    ReasoningLevel.Default, emptyList())
                val failure = runCatching {
                    withContext(SingleAttempt) {
                        providerClient(config, "fake").streamAgent(request, onDelta = {})
                    }
                }.exceptionOrNull()
                assertTrue("$type: $failure", failure is ProviderError.Server)
                assertEquals(type.name, 1, server.requestCount)
            }
        }
    }

    @Test fun aLimitedStreamRefusesBothExtraBytesAndASecondTransmission() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: 1234567890\n\n"))
            server.enqueue(MockResponse().setResponseCode(400))
            val request = Request.Builder().url(server.url("/"))
                .post("{}".toRequestBody("application/json".toMediaType())).build()
            withContext(SingleReply(8)) {
                val first = runCatching { http.sse(request) {} }.exceptionOrNull()
                assertTrue(first is ProviderError.ResponseTooLarge)
                val second = runCatching { http.sse(request) {} }.exceptionOrNull()
                assertTrue(second is IllegalStateException)
            }
            assertEquals(1, server.requestCount)
        }
    }
}

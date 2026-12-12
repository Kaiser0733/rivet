package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleReplyJiTTest {
    // The previous transport had no scoped policy. Exercise its real POST, too.
    private fun oneReply(): CoroutineContext = try {
        Class.forName("com.kaiser.rivet.provider.SingleReply")
            .getConstructor(Int::class.javaPrimitiveType).newInstance(4096) as CoroutineContext
    } catch (_: ClassNotFoundException) {
        EmptyCoroutineContext
    }

    private suspend fun send(server: MockWebServer): String {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Test",
            server.url("/v1").toString(), "fixture")
        val request = AgentRequest("fixture", listOf(AgentMessage.user("hello")), "",
            ReasoningLevel.Default, emptyList())
        return providerClient(config, "test-only").streamAgent(request, onDelta = {}).text
    }

    private fun answer() = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
        "data: {\"choices\":[{\"delta\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n",
    )

    @Test fun retryAfterZeroCannotReplayAPaidMoveOrWake() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(answer())
            val failure = runCatching { withContext(oneReply()) { send(server) } }.exceptionOrNull()
            assertEquals(1, server.requestCount)
            assertEquals("POST", server.takeRequest().method)
            assertTrue(failure is ProviderError.Server)
        }
    }

    @Test fun aLostReplyDoesNotEntitleAnotherAdapterAttempt() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {}\n\n"))
            server.enqueue(answer())
            withContext(oneReply()) {
                assertTrue(runCatching { send(server) }.isFailure)
                val retry = runCatching { send(server) }
                assertEquals(1, server.requestCount)
                assertTrue(retry.isFailure)
            }
        }
    }

    @Test fun theNextOrdinarySendIsIndependentAndKeepsItsExactBody() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(answer()) }
            assertEquals("OK", send(server))
            assertEquals("OK", withContext(oneReply()) { send(server) })
            assertEquals("OK", send(server))
            assertEquals(3, server.requestCount)
            val first = server.takeRequest()
            repeat(2) {
                val next = server.takeRequest()
                assertEquals(first.path, next.path)
                assertEquals(first.headers["Authorization"], next.headers["Authorization"])
                assertEquals(first.body, next.body)
            }
        }
    }
}

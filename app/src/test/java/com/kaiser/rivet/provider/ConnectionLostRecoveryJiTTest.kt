package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentStopReason
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLostRecoveryJiTTest {
    private fun sseOk() = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody("data: ok\n\ndata: [DONE]\n\n")

    @Test fun droppedPostAfterServerReceiptDoesNotAutoRetryInAgentLoop() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(sseOk())
            val url = server.url("/v1/chat/completions").newBuilder().host("127.0.0.1").build()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
            val loop = AgentLoop(
                requestModel = { _, _, _ ->
                    val request = Request.Builder().url(url).post("{}".toRequestBody()).build()
                    client.sse(request) {}
                    AgentResponse("Duplicate.")
                },
                prepareTool = { error("no tools") },
                requestApproval = { error("no approval") },
                retryPreDispatchNetwork = true,
                waitBeforeRetry = { _, _ -> },
            )
            val error = runCatching { loop.run(listOf(AgentMessage.user("Say OK.")), emptyList()) }.exceptionOrNull()
            assertTrue("expected uncertain transport failure, got $error", error is ProviderError)
            val providerError = error as ProviderError
            assertFalse("a POST already received by the server is not pre-dispatch", providerError.isPreDispatchNetwork())
            assertNull("uncertain delivery must not schedule automatic retry", providerError.requestRetryDelay(0))
            assertTrue(providerError.text(),
                "may have received" in providerError.text() && "didn't resend" in providerError.text())
            assertEquals("a POST already received by the server must only be sent once", 1, server.requestCount)
        }
    }

    @Test fun stalledResponseAfterHeadersDoesNotAutoRetry() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: [DONE]\n\n")
                    .setBodyDelay(1, TimeUnit.SECONDS),
            )
            server.enqueue(sseOk())
            val url = server.url("/v1/chat/completions").newBuilder().host("127.0.0.1").build()
            val client = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .build()
            val loop = AgentLoop(
                requestModel = { _, _, _ ->
                    val request = Request.Builder().url(url).post("{}".toRequestBody()).build()
                    client.sse(request) {}
                    AgentResponse("Duplicate.")
                },
                prepareTool = { error("no tools") },
                requestApproval = { error("no approval") },
                waitBeforeRetry = { _, _ -> },
            )
            val error = runCatching { loop.run(listOf(AgentMessage.user("Say OK.")), emptyList()) }.exceptionOrNull()
            assertTrue("expected timeout or network error, got $error", error is ProviderError)
            assertEquals("a stream that already returned HTTP headers must not resend", 1, server.requestCount)
        }
    }

    @Test fun connectionLostErrorIsNeverRetriedByAgentLoop() = runTest {
        for ((allowRetry, retryPreDispatch) in listOf(true to false, false to true)) {
            var attempts = 0
            val loop = AgentLoop(
                requestModel = { _, _, _ ->
                    if (++attempts == 1) throw ProviderError.Network("connection_lost")
                    AgentResponse("Duplicate.")
                },
                prepareTool = { error("no tools") },
                requestApproval = { error("no approval") },
                allowRequestRetry = allowRetry,
                retryPreDispatchNetwork = retryPreDispatch,
                waitBeforeRetry = { _, _ -> },
            )
            val error = runCatching { loop.run(listOf(AgentMessage.user("Say OK.")), emptyList()) }.exceptionOrNull()
            assertEquals("allowRetry=$allowRetry retryPreDispatch=$retryPreDispatch", 1, attempts)
            assertTrue("expected Network error, got $error", error is ProviderError.Network)
        }
    }

    @Test fun genuinePreDispatchDnsAndConnectFailuresRecoverAutomatically() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(sseOk())
            var lookups = 0
            val dnsClient = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (++lookups == 1) throw UnknownHostException(hostname)
                        return listOf(InetAddress.getByName("127.0.0.1"))
                    }
                })
                .build()
            val dnsUrl = server.url("/v1/chat/completions").newBuilder().host("offline.invalid").build()
            var dnsAttempts = 0
            val dnsLoop = AgentLoop(
                requestModel = { _, _, _ ->
                    dnsAttempts++
                    val request = Request.Builder().url(dnsUrl).post("{}".toRequestBody()).build()
                    dnsClient.sse(request) {}
                    AgentResponse("Recovered DNS.")
                },
                prepareTool = { error("no tools") },
                requestApproval = { error("no approval") },
                waitBeforeRetry = { _, _ -> },
            )
            val dnsResult = dnsLoop.run(listOf(AgentMessage.user("Say OK.")), emptyList())
            assertEquals(AgentStopReason.Completed, dnsResult.stopReason)
            assertEquals(2, dnsAttempts)
            assertEquals(1, server.requestCount)
            assertEquals("Recovered DNS.", dnsResult.messages.last { it.role == AgentRole.Assistant }.text)

            // Allocate and immediately release a separate local port while MockWebServer stays bound.
            val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            server.enqueue(sseOk())
            val liveUrl = server.url("/v1/chat/completions").newBuilder().host("127.0.0.1").build()
            val refusedUrl = liveUrl.newBuilder().port(closedPort).build()
            val connectClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
            var connectAttempts = 0
            val connectLoop = AgentLoop(
                requestModel = { _, _, _ ->
                    val target = if (++connectAttempts == 1) refusedUrl else liveUrl
                    val request = Request.Builder().url(target).post("{}".toRequestBody()).build()
                    connectClient.sse(request) {}
                    AgentResponse("Recovered connect.")
                },
                prepareTool = { error("no tools") },
                requestApproval = { error("no approval") },
                allowRequestRetry = false,
                retryPreDispatchNetwork = true,
                waitBeforeRetry = { _, _ -> },
            )
            val connectResult = connectLoop.run(listOf(AgentMessage.user("Say OK.")), emptyList())
            assertEquals(AgentStopReason.Completed, connectResult.stopReason)
            assertEquals(2, connectAttempts)
            assertEquals(2, server.requestCount)
            assertEquals("Recovered connect.", connectResult.messages.last { it.role == AgentRole.Assistant }.text)
        }
    }

    @Test fun progressedTurnsStayManualOnly() {
        var attempts = 0
        val persisted = mutableListOf<AgentMessage>()
        val loop = AgentLoop(
            requestModel = { _, _, onText ->
                attempts++
                onText("Half-written")
                throw ProviderError.Network("reset")
            },
            prepareTool = { error("no tools") },
            requestApproval = { error("no approval") },
            retryPreDispatchNetwork = true,
            waitBeforeRetry = { _, _ -> },
        )
        val error = runBlocking {
            runCatching {
                loop.run(listOf(AgentMessage.user("Say OK.")), emptyList(), onMessage = { persisted += it })
            }.exceptionOrNull()
        }
        assertEquals(1, attempts)
        assertTrue(error is ProviderError.Network)
        assertEquals(1, persisted.size)
        assertTrue(persisted.single().text.startsWith("Half-written"))
    }
}

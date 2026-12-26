package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentStopReason
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLostRecoveryJiTTest {
    @Test fun socketDropBeforeAnyModelPayloadIsMarkedRecoverable() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.start()
            val request = Request.Builder()
                .url(server.url("/v1/chat/completions"))
                .post("{}".toRequestBody())
                .build()
            val error = runCatching { OkHttpClient().sse(request) {} }.exceptionOrNull()
            assertTrue("expected a connection failure, got $error", error is ProviderError.Network)
            assertEquals("connection_lost", (error as ProviderError.Network).reason)
        }
    }

    @Test fun onlyZeroPayloadConnectionLossIsCredentialFreeRecoverable() {
        assertTrue(canRecoverWithoutResend(ProviderError.Network("connection_lost")))
        assertFalse("a progressed/reset connection must not silently resend",
            canRecoverWithoutResend(ProviderError.Network("reset")))
        assertFalse("a socket timeout after dispatch must not silently resend",
            canRecoverWithoutResend(ProviderError.Timeout("socket")))
    }

    @Test fun connectionLostIsRetriedByAgentLoopForCredentialFreeTurns() = runTest {
        var attempts = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (++attempts == 1) throw ProviderError.Network("connection_lost")
                AgentResponse("Recovered.")
            },
            prepareTool = { error("no tools") },
            requestApproval = { error("no approval") },
            retryPreDispatchNetwork = true,
            waitBeforeRetry = { _, _ -> },
        )
        val result = loop.run(listOf(AgentMessage.user("Say OK.")), emptyList())
        assertEquals(2, attempts)
        assertEquals(AgentStopReason.Completed, result.stopReason)
        assertEquals("Recovered.", result.messages.last { it.role == AgentRole.Assistant }.text)
    }

    @Test fun progressedTurnsStayManualOnly() {
        var attempts = 0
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
            runCatching { loop.run(listOf(AgentMessage.user("Say OK.")), emptyList()) }.exceptionOrNull()
        }
        assertEquals(1, attempts)
        assertTrue(error is ProviderError.Network)
    }
}

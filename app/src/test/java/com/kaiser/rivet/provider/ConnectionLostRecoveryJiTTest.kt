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
            val error = runCatching { OkHttpClient().sse(request) }.exceptionOrNull()
            assertTrue("expected a connection failure, got $error", error is ProviderError.Network)
            assertEquals("connection_lost", (error as ProviderError.Network).reason)
        }
    }

    @Test fun credentialFreeTurnCanRecoverAfterConnectionLoss() {
        val cleanTurn = listOf(AgentMessage.user("Write the note"))
        val lost = ProviderError.Network("connection_lost")
        assertTrue("a failed first request with no model progress must be recoverable",
            canRecoverWithoutResend(cleanTurn, lost))
        assertFalse("a socket timeout after dispatch must not silently resend",
            canRecoverWithoutResend(cleanTurn, ProviderError.Timeout("socket")))
        val midTurn = cleanTurn + AgentMessage.assistant("Already answered.")
        assertFalse("a failed follow-up request after a completed reply must not silently resend",
            canRecoverWithoutResend(midTurn, lost))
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
        val progressed = listOf(AgentMessage.user("Say OK.")) +
            AgentMessage.assistant("Half-written")
        assertFalse("an answered turn must not auto-recover",
            canRecoverWithoutResend(listOf(AgentMessage.user("Say OK.")), ProviderError.Network("reset")))
        assertFalse("a prior assistant reply must not auto-recover",
            canRecoverWithoutResend(progressed, ProviderError.Network("connection_lost")))
    }
}

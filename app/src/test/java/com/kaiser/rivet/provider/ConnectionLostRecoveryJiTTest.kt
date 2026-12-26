package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionLostRecoveryJiTTest {
    @Test fun lostConnectionAfterDispatchCanRecoverWithoutResendingWhenNoProgressArrived() {
        val probe = runCatching {
            Class.forName("com.kaiser.rivet.provider.ConnectionLostRecoveryKt")
                .getDeclaredMethod("canRecoverWithoutResend", List::class.java, ProviderError::class.java)
        }
        if (probe.isFailure) {
            throw AssertionError("Connection-lost recovery is absent: connection loss after dispatch never auto-recovers")
        }
        val method = probe.getOrThrow()
        @Suppress("UNCHECKED_CAST")
        fun canRecoverWithoutResend(messages: List<AgentMessage>, error: ProviderError): Boolean =
            method.invoke(null, messages, error) as Boolean

        val cleanTurn = listOf(AgentMessage.user("Write the note"))
        val lost = ProviderError.Network("pre_dispatch_lost")
        assertTrue("a single failed POST with no model progress must be recoverable",
            canRecoverWithoutResend(cleanTurn, lost))
        assertFalse("a socket inactivity timeout after dispatch must not silently resend",
            canRecoverWithoutResend(cleanTurn, ProviderError.Timeout("socket")))
        val midTurn = cleanTurn + AgentMessage.assistant("Already answered.")
        assertFalse("a failed follow-up request after a completed reply must not silently resend",
            canRecoverWithoutResend(midTurn, lost))
    }

    @Test fun preDispatchLostIsRetriedByAgentLoopWithoutResendingProgressedStreams() = kotlinx.coroutines.test.runTest {
        var attempts = 0
        val loop = com.kaiser.rivet.agent.AgentLoop(
            requestModel = { _, _, _ ->
                if (++attempts == 1) throw ProviderError.Network("pre_dispatch_lost")
                com.kaiser.rivet.agent.AgentResponse("Recovered.")
            },
            prepareTool = { error("no tools") },
            requestApproval = { error("no approval") },
            retryPreDispatchNetwork = true,
            waitBeforeRetry = { _, _ -> },
        )
        val result = loop.run(listOf(AgentMessage.user("Say OK.")), emptyList())
        assertEquals(2, attempts)
        assertEquals(com.kaiser.rivet.agent.AgentStopReason.Completed, result.stopReason)
        assertEquals("Recovered.", result.messages.last { it.role == com.kaiser.rivet.agent.AgentRole.Assistant }.text)
    }

    @Test fun progressedStreamFailuresStillStopWithoutAResend() {
        // A stream that already delivered visible text does not satisfy the credential-free
        // invariant, so the uncertain-delivery error must remain manual-only.
        val progressed = listOf(AgentMessage.user("Say OK.")) +
            AgentMessage.assistant("Half-written")
        assertFalse("an answered turn must not auto-recover",
            canRecoverWithoutResend(listOf(AgentMessage.user("Say OK.")), ProviderError.Network("reset")))
        assertFalse("a prior assistant reply must not auto-recover",
            canRecoverWithoutResend(progressed, ProviderError.Network("pre_dispatch_lost")))
    }
}

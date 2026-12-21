package com.kaiser.rivet.provider

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyJiTTest {
    @Test fun preDispatchNetworkFailuresGetExtendedBoundedBackoff() {
        for (reason in listOf("connect", "dns")) {
            val error = ProviderError.Network(reason)
            assertNotNull(error.requestRetryDelay(5))
            assertNotNull(error.requestRetryDelay(7))
            assertNull("retry budget is still bounded", error.requestRetryDelay(8))
            val late = error.requestRetryDelay(6) ?: error("retry 6 must be allowed")
            assertTrue("late backoff must exceed the old 10s cap: $late", late > 10_000L)
            assertTrue("late backoff must stay bounded: $late", late <= 30_000L)
        }
    }

    @Test fun possiblyChargedAndNonPreDispatchFailuresNeverRetry() {
        for (reason in listOf("reset", "StreamResetException", "tls", "permission", "SocketException")) {
            assertNull(ProviderError.Network(reason).requestRetryDelay(0))
        }
        assertNull(ProviderError.Timeout("idle").requestRetryDelay(0))
        assertNull(ProviderError.Server(503).requestRetryDelay(5))
        assertTrue(ProviderError.Server(503).requestRetryDelay(4)!! <= 10_000L)
    }
}

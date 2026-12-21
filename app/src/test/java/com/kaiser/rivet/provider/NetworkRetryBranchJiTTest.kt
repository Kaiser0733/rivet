package com.kaiser.rivet.provider

import java.net.NoRouteToHostException
import java.net.SocketException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRetryBranchJiTTest {
    @Test fun connectAndDnsFailuresRetryButAmbiguousDeliveriesDoNot() {
        for (reason in listOf("connect", "dns")) {
            val error = ProviderError.Network(reason)
            val delay = error.requestRetryDelay(0)
            assertNotNull("$reason must retry before any POST is sent", delay)
            assertTrue(delay!! > 0)
            assertNotNull(error.requestRetryDelay(4))
            assertNull("retry budget is bounded", error.requestRetryDelay(100))
        }
        for (reason in listOf("reset", "StreamResetException", "tls", "permission", "SocketException")) {
            assertNull("$reason may hide a charged POST", ProviderError.Network(reason).requestRetryDelay(0))
        }
    }

    @Test fun androidUnreachableConnectFailuresAreClassifiedAndRetried() {
        val noRoute = networkError(NoRouteToHostException("No route to host"))
        assertTrue(noRoute is ProviderError.Network)
        assertEquals("connect", (noRoute as ProviderError.Network).reason)
        assertNotNull("a pre-dispatch route failure must be retried", noRoute.requestRetryDelay(0))

        val unreachable = networkError(SocketException("Network is unreachable"))
        assertTrue(unreachable is ProviderError.Network)
        assertEquals("connect", (unreachable as ProviderError.Network).reason)
        assertNotNull("a pre-dispatch offline failure must be retried", unreachable.requestRetryDelay(0))
    }
}

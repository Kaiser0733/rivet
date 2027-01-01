package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.ProviderType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CacheAuditJiTTest {
    @Test fun perTurnAuditReportsCachedUncachedTokensAndPrefixChanges() = runBlocking {
        val sessions = CodingSessions(RuntimeEnvironment.getApplication())
        val id = sessions.load().id!!
        val first = listOf(AgentMessage.user("Inspect"))
        val changed = listOf(AgentMessage.user("Inspect the changed target"))
        sessions.recordUsage(id, "turn-1", "p", "m", AgentUsage(1_000, 10, 990), first, "system",
            providerType = ProviderType.OpenAiCompatible)
        sessions.recordUsage(id, "turn-1", "p", "m", AgentUsage(1_000, 10, 0), first, "system",
            providerType = ProviderType.OpenAiCompatible)
        sessions.recordUsage(id, "turn-2", "p", "m", AgentUsage(2_000, 20, 1_000), changed, "system",
            providerType = ProviderType.OpenAiCompatible)
        val report = sessions.usage(id).diagnostics()
        assertTrue(report, "Per-turn cache" in report)
        assertTrue(report, "cached 990" in report)
        assertTrue(report, "uncached 1010" in report)
        assertTrue(report, "cached 1000" in report)
        assertTrue(report, "prefix changed: message 0 changed: user -> user" in report)
        assertFalse(report, "%" in report)
        val last = sessions.chatUsage(id).first()
        assertTrue(last?.lastTurnCachePercent == 50)
    }
}

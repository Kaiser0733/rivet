package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.EndpointCatalog
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.footerWindow
import org.junit.Assert.*
import org.junit.Test

class RouteSpendTest {
    private val glm = ProviderConfig("r", ProviderType.OpenAiCompatible, "River", "https://api.river.ai/v1", "GLM-5.3")
    private val free = glm.copy(baseUrl = "https://api.z.ai/api/paas/v4", model = "glm-4.7-flash")
    private val unknown = glm.copy(baseUrl = "https://gateway.example/v1")
    private val ledger = RunSpendLedger({ _, _ -> }, { null }, { false })
    private val usage = AgentUsage(inputTokens = 10_000, outputTokens = 1_000)

    @Test fun riverGlmUsesItsDeploymentWindowAndInferenceRates() {
        assertEquals(1_048_576, glm.footerWindow())
        assertEquals(.01472, ledger.record(glm, usage, false).runSpendUsd, 1e-10)
        val cached = usage.copy(cacheReadTokens = 5_000)
        assertEquals(.02449, ledger.record(glm, cached, false).runSpendUsd, 1e-10)
        assertNull(EndpointCatalog.lookup(unknown))
        assertNull(EndpointCatalog.lookup(glm.copy(model = "glm-5.3")))
    }

    @Test fun freeCallsDoNotErasePaidCallsOrGetTheManualFallback() {
        val ledger = RunSpendLedger({ _, _ -> }, { 9.0 }, { false })
        val paid = glm.copy(model = "deepseek-ai/DeepSeek-V4.1-Flash-1017")
        assertEquals("$0.0017", ledger.record(paid, usage, false).label)
        for (id in listOf("glm-4.5-flash", "glm-4.6v-flash", "glm-4.7-flash")) {
            val after = ledger.record(free.copy(model = id), usage, false)
            assertFalse(after.containsUnpriced)
            assertEquals("$0.0017", after.label)
            assertEquals(.00168, after.runSpendUsd, 1e-10)
        }
        ledger.resetRun()
        assertEquals("$0.00", ledger.record(free, usage, false).label)
        assertEquals("$0.00", ledger.record(free, usage, false).label)
    }

    @Test fun publishedFreePreservesThePaidTotalWithoutAManualPrice() {
        val paid = glm.copy(model = "deepseek-ai/DeepSeek-V4.1-Flash-1017")
        val first = ledger.record(paid, usage, false)
        assertEquals(first.label, ledger.record(free, usage, false).label)
        assertFalse(ledger.record(free, usage, false).containsUnpriced)
    }
}

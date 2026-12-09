package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.EndpointCatalog
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpendAccountingTest {
    private fun price(model: String) = EndpointCatalog.lookup(
        ProviderConfig("test", ProviderType.OpenAi, "OpenAI", ProviderType.OpenAi.defaultBaseUrl, model)
    )?.pricing

    @Test fun noRangeForAnUnpricedModel() {
        assertNull(SpendAccounting.estimateRange(null, 1L..2L, 1L..2L))
    }

    @Test fun presentAndRecoveredLabelsMustBeDollarAmounts() {
        for (label in listOf("$1.23", "<$0.0001", "$0.00")) assertEquals(label, SpendAccounting.visibleUsd(label))
        for (label in listOf(null, "Unpriced model", "unknown price", "$?", "$-2.00")) assertNull(SpendAccounting.visibleUsd(label))
    }

    @Test fun knownAndUnknownPricingDegradeHonestly() {
        val usage = AgentUsage(inputTokens = 10_000, outputTokens = 2_000)
        assertNotNull(SpendAccounting.cost(usage, price("gpt-4o"), ProviderType.OpenAi))
        assertNull(SpendAccounting.cost(usage, price("unknown"), ProviderType.OpenAiCompatible))
        assertEquals(0.014, SpendAccounting.cost(usage, null, ProviderType.OpenAiCompatible, 1.0)!!, 1e-9)
        assertEquals("$1.23", SpendAccounting.liveLabel(1.23))
        assertNull(SpendAccounting.liveLabel(0.0))
    }

    @Test fun openAiInclusiveUsagePricesCachedInputAndReasoningOnce() {
        val usage = AgentUsage(inputTokens = 1_000, outputTokens = 200, cacheReadTokens = 600,
            reasoningTokens = 80, totalTokens = 1_200)
        val pricing = ModelPricing(2.0, 8.0, cacheReadPerMillionUsd = 0.20)
        assertEquals(0.00252, SpendAccounting.cost(usage, pricing, ProviderType.OpenAi)!!, 1e-9)
        assertEquals(1_200L, SpendAccounting.tokens(usage.copy(totalTokens = null), ProviderType.OpenAi))
    }

    @Test fun anthropicReportsSeparateCacheAndOutputBuckets() {
        val usage = AgentUsage(inputTokens = 400, outputTokens = 200, cacheReadTokens = 600, cacheCreationTokens = 100)
        val pricing = ModelPricing(2.0, 8.0, cacheReadPerMillionUsd = 0.20, cacheWritePerMillionUsd = 2.50)
        assertEquals(0.00277, SpendAccounting.cost(usage, pricing, ProviderType.Anthropic)!!, 1e-9)
        assertEquals(1_300L, SpendAccounting.tokens(usage, ProviderType.Anthropic))
    }

    @Test fun geminiReportsThoughtsSeparatelyFromCandidateOutput() {
        val usage = AgentUsage(inputTokens = 1_000, outputTokens = 120, reasoningTokens = 80, cacheReadTokens = 600)
        val pricing = ModelPricing(2.0, 8.0, cacheReadPerMillionUsd = 0.20)
        assertEquals(0.00252, SpendAccounting.cost(usage, pricing, ProviderType.Gemini)!!, 1e-9)
        assertEquals(1_200L, SpendAccounting.tokens(usage, ProviderType.Gemini))
    }

    @Test fun omittedUsageFallsBackToALabelledTextEstimate() {
        val usage = SpendAccounting.estimatedUsage(inputChars = 4_001, outputChars = 3)
        assertEquals(1_001L, usage.inputTokens)
        assertEquals(1L, usage.outputTokens)
        assertEquals(1_002L, SpendAccounting.tokens(usage, ProviderType.OpenAi))
        assertNotNull(SpendAccounting.cost(usage, price("gpt-4o"), ProviderType.OpenAi))
    }
}

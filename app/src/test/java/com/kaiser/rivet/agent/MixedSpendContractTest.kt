package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import org.junit.Assert.*
import org.junit.Test

class MixedSpendContractTest {
    @Test fun aPricedWorkerAfterAnUnpricedCallCannotRestoreAWholeRunEstimate() {
        val ledger = RunSpendLedger({ _, _ -> }, { null }, { false })
        val known = ProviderConfig("known", ProviderType.OpenAi, "OpenAI",
            ProviderType.OpenAi.defaultBaseUrl, "gpt-4o")
        val unknown = known.copy(id = "private", model = "private-model")
        val usage = AgentUsage(inputTokens = 100_000, outputTokens = 20_000)
        ledger.record(known, usage, false)
        ledger.record(unknown, usage, false)
        val mixed = ledger.record(known, usage, false)
        assertEquals("Known subtotal $0.90 (some calls unpriced)", mixed.label)
        assertTrue(mixed.containsUnpriced)
        assertEquals(0.90, mixed.runSpendUsd, 1e-8)
        assertEquals(360_000L, mixed.runSpendTokens)
        ledger.resetRun()
        assertEquals("$0.45", ledger.record(known, usage, false).label)
    }

    @Test fun incompleteUsdCoverageShowsOnlyTheKnownSubtotal() {
        val paid = ProviderConfig("river", ProviderType.OpenAiCompatible, "River", "https://api.river.ai/v1",
            "deepseek-ai/DeepSeek-V4.1-Flash-1017")
        val unknown = paid.copy(baseUrl = "https://gateway.example/v1")
        val usage = AgentUsage(inputTokens = 10_000, outputTokens = 1_000)
        val ledger = RunSpendLedger({ _, _ -> }, { null }, { false })
        assertNull(ledger.record(unknown, usage, false).label)
        assertEquals("Known subtotal $0.0017 (some calls unpriced)", ledger.record(paid, usage, false).label)
        assertEquals("Known subtotal $0.0017 (some calls unpriced)", ledger.record(unknown, usage, false).label)
        assertEquals("Known subtotal $0.0034 (some calls unpriced)", ledger.record(paid, usage, false).label)
        ledger.resetRun()
        assertNull(ledger.record(unknown, usage, false).label)
    }
}

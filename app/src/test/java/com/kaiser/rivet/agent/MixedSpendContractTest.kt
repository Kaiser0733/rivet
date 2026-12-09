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
        assertNull(mixed.label)
        assertEquals(0.90, mixed.runSpendUsd, 1e-8)
        assertEquals(360_000L, mixed.runSpendTokens)
        ledger.resetRun()
        assertEquals("$0.45", ledger.record(known, usage, false).label)
    }
}

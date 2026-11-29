package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RunSpendLedgerTest {
    private fun cloudConfig(id: String) =
        ProviderConfig(id, ProviderType.OpenAi, "Cloud", "https://example.invalid/v1", "gpt-4o")

    @Test fun unpricedModelStillRecordsTokens() {
        var storedTokens = 0L
        val ledger = RunSpendLedger({ cost, tokens ->
            assertEquals(0.0, cost, 0.0)
            storedTokens += tokens
        }, { null })
        val config = cloudConfig("unknown").copy(model = "unknown-model")
        val recorded = ledger.record(config, AgentUsage(inputTokens = 500_000, outputTokens = 1), estimated = false)
        assertEquals(SpendAccounting.UNPRICED, recorded.label)
        assertEquals(500_001L, recorded.runSpendTokens)
        assertEquals(500_001L, storedTokens)
        assertFalse(recorded.spendFromEstimate)
    }

    @Test fun coordinatorAndWorkersSumIntoTheSameRunTotal() = runBlocking {
        var storedCost = 0.0
        var storedTokens = 0L
        val ledger = RunSpendLedger({ cost, tokens ->
            storedCost += cost
            storedTokens += tokens
        }, { null })
        val usage = AgentUsage(inputTokens = 100_000, outputTokens = 20_000)
        val results = listOf("coord", "worker-1", "worker-2").map { id ->
            async(Dispatchers.Default) { ledger.record(cloudConfig(id), usage, estimated = false) }
        }.awaitAll()

        assertEquals(1.35, storedCost, 0.0001)
        assertEquals(360_000L, storedTokens)
        assertEquals(1.35, results.maxOf { it.runSpendUsd }, 0.0001)

        val next = ledger.record(cloudConfig("worker-1"), usage, estimated = false)
        assertEquals(1.80, next.runSpendUsd, 0.0001)
        assertEquals(480_000L, next.runSpendTokens)
    }

    @Test fun localModelsRecordNoSpendAndPreserveCloudLabelWhenMixed() {
        val ledger = RunSpendLedger({ _, _ -> }, { null })
        val usage = AgentUsage(inputTokens = 100_000, outputTokens = 20_000)
        val local = cloudConfig("local").copy(baseUrl = "http://127.0.0.1:11434")
        assertNull(ledger.record(local, usage, estimated = true).label)
        val cloud = ledger.record(cloudConfig("coord"), usage, estimated = false)
        val mixed = ledger.record(local, usage, estimated = true)
        assertEquals(cloud.label, mixed.label)
        assertEquals(cloud.runSpendUsd, mixed.runSpendUsd, 0.0)
        assertFalse(mixed.spendFromEstimate)
    }

    @Test fun localEndpointTokensContinueAccumulating() {
        var storedTokens = 0L
        val ledger = RunSpendLedger({ cost, tokens ->
            assertEquals(0.0, cost, 0.0)
            storedTokens += tokens
        }, { null })
        val config = cloudConfig("local").copy(baseUrl = "local://")
        val usage = AgentUsage(inputTokens = 500_000, outputTokens = 100)
        ledger.record(config, usage, estimated = false)
        val next = ledger.record(config, usage, estimated = false)
        assertEquals(1_000_200L, next.runSpendTokens)
        assertEquals(1_000_200L, storedTokens)
    }
}

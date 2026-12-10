package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.RunSpendLedger
import com.kaiser.rivet.agent.SpendAccounting
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentPool
import com.kaiser.rivet.subagent.SubagentPoolState
import org.junit.Assert.*
import org.junit.Test

class CatalogFooterContractTest {
    private val river = ProviderConfig("r", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val usage = AgentUsage(inputTokens = 272_000, outputTokens = 10_000, cacheReadTokens = 72_000)
    private val ledger = RunSpendLedger({ _, _ -> }, { null }, isLocalEndpoint = { false })

    @Test fun publishedWindowIsVisibleOnTheNamedDeployment() {
        val reading = contextReading(river, 272_000)
        assertEquals(1_048_576, reading.contextWindow)
        assertEquals(26, reading.percent)
        assertTrue(reading.matches(river))
    }

    @Test fun runningCostUsesRiversThreeTokenRates() {
        val first = ledger.record(river, usage, false)
        assertEquals(0.0289728, first.runSpendUsd, 1e-10)
        assertEquals("$0.03", first.label)
        assertEquals("$0.06", ledger.record(river, usage, false).label)
    }

    @Test fun openRouterPricesTheSameCheckpointAtItsOwnRate() {
        val openRouter = river.copy(type = ProviderType.OpenRouter, baseUrl = ProviderType.OpenRouter.defaultBaseUrl,
            model = "deepseek/deepseek-v4.1-flash-1017")
        assertEquals(0.006072, ledger.record(openRouter, usage, false).runSpendUsd, 1e-10)
    }

    @Test fun unknownModelKeepsTheTokenCountWithoutAPriceOrPercentage() {
        val custom = river.copy(model = "my-private-model")
        assertEquals(272_000L, contextReading(custom, 272_000).usedTokens)
        assertNull(contextReading(custom, 272_000).percent)
        assertNull(ledger.record(custom, usage, false).label)
    }

    @Test fun noPreflightPricePlaceholder() {
        assertNull(SpendAccounting.estimateRange(null, 10L..20L, 1L..2L))
    }

    @Test fun workerLabelHasNoInventedWindowOrPricePlaceholder() {
        val custom = river.copy(model = "my-private-model")
        val pool = SubagentPool.resolve(SubagentPoolState(entries = listOf(PoolEntry(custom.id, custom.model))),
            listOf(custom))
        assertEquals("River · my-private-model", pool.entries.single().label)
    }

    @Test fun familiarModelOnACustomGatewayDoesNotInheritItsPublishersBill() {
        val custom = river.copy(type = ProviderType.OpenAi, baseUrl = "https://my-gateway.example/v1", model = "gpt-4o")
        assertNull(ledger.record(custom, usage, false).label)
        assertNull(contextReading(custom, 272_000).percent)
    }
}

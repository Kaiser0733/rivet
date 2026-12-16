package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.TokenEstimateSource
import org.junit.Assert.*
import org.junit.Test

class TurnOutputJiTTest {
    private fun route(type: ProviderType, max: Int?) =
        ProviderConfig("fixture", type, "Provider", type.defaultBaseUrl, "custom-model",
            modelContextLimit = ModelContextLimit("custom-model", type.defaultBaseUrl, 256_000, max))

    @Test fun openRouterOmitsInventedCapsAndReservesOnlyForPlanning() {
        val config = route(ProviderType.OpenRouter, null)
        assertNull(config.requestOutputLimit())
        assertTrue(ContextBudget.assess(config, null, TokenEstimateSource.Unknown).reservedTokens > 0)
    }

    @Test fun openRouterUsesTheActualProviderValueOrManualSetting() {
        val config = route(ProviderType.OpenRouter, 48_000)
        assertEquals(48_000, config.requestOutputLimit())
        assertEquals(48_000, ContextBudget.assess(config, null, TokenEstimateSource.Unknown).reservedTokens)
        assertEquals(4_096, config.withManualMaxOutputTokens(4_096).requestOutputLimit())
    }

    @Test fun largeProviderMaximumDoesNotConsumeTheWholeCombinedWindow() {
        val config = route(ProviderType.OpenRouter, 256_000)
        assertTrue(ContextBudget.assess(config, null, TokenEstimateSource.Unknown).reservedTokens < 256_000)
    }

    @Test fun anthropicDoesNotTruncateALargerAdvertisedMaximumAtItsUnknownModelFallback() {
        val config = route(ProviderType.Anthropic, 48_000)
        assertEquals(48_000, anthropicOutputCeiling(config))
        assertEquals(7_000, anthropicOutputCeiling(config.withManualMaxOutputTokens(7_000)))
    }
}

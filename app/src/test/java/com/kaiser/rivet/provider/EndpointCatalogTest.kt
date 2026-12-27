package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.RunSpendLedger
import com.kaiser.rivet.agent.SpendAccounting
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class EndpointCatalogTest {
    private val river = ProviderConfig("id", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val router = river.copy(baseUrl = "https://openrouter.ai/api/v1", model = "openai/gpt-6.2-astra")

    @Test fun noRatesForLookalikesOtherPlansOrUnlistedModelIds() {
        listOf("http://api.river.ai/v1", "https://fakeapi.river.ai/v1", "https://notopenrouter.ai/api/v1",
            "https://api.river.ai/promo/v1", "https://api.river.ai:444/v1",
            "https://api.river.ai@other.example/v1", "https://api.river.ai/v1?plan=free").forEach {
            assertNull(it, EndpointCatalog.lookup(river.copy(baseUrl = it)))
        }
        assertNull(EndpointCatalog.lookup(river.copy(model = river.model + ":free")))
        assertNull(EndpointCatalog.lookup(router.copy(type = ProviderType.ChatGptPlan)))
        assertEquals(0.12, EndpointCatalog.lookup(river.copy(baseUrl = "https://API.RIVER.AI:443/v1/chat/completions/"))
            ?.pricing?.inputPerMillionUsd)
    }

    @Test fun publishedWindowsYieldToRealDeploymentLimits() {
        val observed = river.copy(modelContextLimit = ModelContextLimit(river.model, river.baseUrl, 64_000))
        assertEquals(64_000, observed.footerWindow())
        assertEquals(32_000, observed.withManualContextWindow(32_000).footerWindow())
        assertNull(river.copy(baseUrl = "https://gateway.example/v1").footerWindow())
    }

    @Test fun aCurrencyIsNotARateInDollars() {
        val sarvam = river.copy(baseUrl = "https://api.sarvam.ai/v2", model = "deepseekv4.1-flash-1017")
        assertEquals(1_048_576, sarvam.footerWindow())
        assertNull(EndpointCatalog.lookup(sarvam)?.pricing)
    }

    @Test fun contextPriceBandsApplyToTotalPromptNotOnlyCacheMisses() {
        val rates = requireNotNull(EndpointCatalog.lookup(router)?.pricing)
        assertEquals(8.0, rates.forPrompt(271_999).inputPerMillionUsd, 0.0)
        assertEquals(16.0, rates.forPrompt(272_000).inputPerMillionUsd, 0.0)
        val usage = AgentUsage(inputTokens = 272_000, outputTokens = 10_000, cacheReadTokens = 72_000)
        assertEquals(3.8576, SpendAccounting.cost(usage, rates, ProviderType.OpenAiCompatible)!!, 1e-9)
    }

    @Test fun anUnsplitTotalIsNotAZeroDollarCharge() {
        val rates = EndpointCatalog.lookup(river)?.pricing
        assertNull(SpendAccounting.cost(AgentUsage(totalTokens = 40_000), rates, river.type))
    }

    @Test fun deepSeekUsesItsOwnPeakHoursAndHolidayException() {
        fun rate(utc: String) = DeepSeekRates.at("deepseek-flash", Instant.parse(utc))?.inputPerMillionUsd
        assertEquals(0.30, rate("2026-12-09T01:00:00Z"))
        assertEquals(0.15, rate("2026-12-09T04:00:00Z"))
        assertEquals(0.30, rate("2026-12-09T09:59:59Z"))
        assertEquals(0.15, rate("2026-12-09T10:00:00Z"))
        assertEquals(0.15, rate("2026-12-12T03:00:00Z"))
        assertEquals(0.15, rate("2027-02-08T02:00:00Z"))
        assertNull(rate("2028-02-08T02:00:00Z"))
        val root = Json.parseToJsonElement("""{"usage":{"prompt_tokens":50,"prompt_cache_hit_tokens":40}}""").jsonObject
        assertEquals(40L, openAiUsage(root, billingScope = "deepseek")?.cacheReadTokens)
        assertEquals(40L, openAiUsage(root)?.cacheReadTokens)
    }

    @Test fun routerReportedCostWinsOverItsRoutingEstimate() {
        val json = Json.parseToJsonElement("""{"usage":{"prompt_tokens":272000,"completion_tokens":10,"cost":0.1912}}""").jsonObject
        assertNull(openAiUsage(json)?.reportedCostUsd)
        val usage = requireNotNull(openAiUsage(json, billingScope = "openrouter"))
        val ledger = RunSpendLedger({ _, _ -> }, { null }, { false })
        assertEquals(0.1912, ledger.record(router, usage, false).runSpendUsd, 0.0)
        val free = Json.parseToJsonElement("""{"usage":{"prompt_tokens":8,"cost":0}}""").jsonObject
        assertEquals(0.0, openAiUsage(free, billingScope = "openrouter")?.reportedCostUsd)
        for (bad in listOf("-1", "\"NaN\"", "\"Infinity\"", "null")) {
            val root = Json.parseToJsonElement("""{"usage":{"prompt_tokens":5,"cost":$bad}}""").jsonObject
            assertNull(openAiUsage(root, billingScope = "openrouter")?.reportedCostUsd)
        }
    }
}

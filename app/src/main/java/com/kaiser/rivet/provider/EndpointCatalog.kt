package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ModelPricing
import java.net.URI
import java.time.Instant
import java.util.Locale

internal data class EndpointModel(val contextWindow: Int, val pricing: ModelPricing?)

internal object EndpointCatalog {
    // A host can sell the same model under a separate coding plan or a regional tariff.
    private val routes = mapOf(
        "api.openai.com/v1" to "openai",
        "api.anthropic.com" to "anthropic", "api.anthropic.com/v1" to "anthropic",
        "generativelanguage.googleapis.com" to "google", "generativelanguage.googleapis.com/v1beta" to "google",
        "generativelanguage.googleapis.com/v1beta/openai" to "google",
        "openrouter.ai/api/v1" to "openrouter",
        "api.deepseek.com" to "deepseek", "api.deepseek.com/v1" to "deepseek",
        "api.deepseek.com/anthropic" to "deepseek",
        "api.river.ai/v1" to "river", "api.sarvam.ai/v2" to "sarvam",
        "api.groq.com/openai/v1" to "groq", "api.mistral.ai/v1" to "mistral",
        "api.together.xyz/v1" to "togetherai", "api.together.ai/v1" to "togetherai",
        "api.fireworks.ai/inference/v1" to "fireworks-ai", "api.cerebras.ai/v1" to "cerebras",
        "api.x.ai/v1" to "xai", "api.moonshot.ai/v1" to "moonshotai",
        "api.z.ai/api/paas/v4" to "zai", "api.cohere.com/compatibility/v1" to "cohere",
        "api.perplexity.ai" to "perplexity", "api.ai21.com/studio/v1" to "ai21",
        "integrate.api.nvidia.com/v1" to "nvidia",
    )

    fun scope(config: ProviderConfig): String? {
        if (config.type == ProviderType.Local || config.type == ProviderType.ChatGptPlan) return null
        val url = runCatching { URI(config.baseUrl.trim()) }.getOrNull() ?: return null
        if (!"https".equals(url.scheme, ignoreCase = true) || (url.port != -1 && url.port != 443) ||
            url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null) return null
        val host = url.host?.lowercase(Locale.ROOT) ?: return null
        val path = url.rawPath.orEmpty().trimEnd('/').removeSuffix("/chat/completions")
        return routes[host + path]
    }

    private val entries by lazy {
        val stream = EndpointCatalog::class.java.getResourceAsStream("/model-prices.tsv")
        stream?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }.associate { line ->
                val fields = line.split('\t')
                val bands = fields.drop(3).map { field ->
                    val (from, input, output, read, write) = field.split(':')
                    from.toLong() to ModelPricing(input.toDouble(), output.toDouble(), read.toDouble(), write.toDouble())
                }
                val price = bands.firstOrNull()?.second?.copy(contextBands = bands.drop(1))
                (fields[0] to fields[1]) to EndpointModel(fields[2].toInt(), price)
            }
        }.orEmpty()
    }

    fun lookup(config: ProviderConfig, model: String = config.model): EndpointModel? {
        val provider = scope(config) ?: return null
        val id = if (config.type == ProviderType.Gemini) model.removePrefix("models/") else model
        val entry = entries[provider to id] ?: return null
        return if (provider == "deepseek") entry.copy(pricing = DeepSeekRates.at(id, Instant.now())) else entry
    }
}

internal fun ProviderConfig.footerWindow(model: String = this.model): Int? {
    val limits = resolveLimits(model)
    return when (limits.input.source) {
        LimitSource.KnownTable, LimitSource.Default, LimitSource.UsageFloor -> EndpointCatalog.lookup(this, model)?.contextWindow
        else -> limits.input.tokens.takeIf { limits.windowKnown }
    }
}

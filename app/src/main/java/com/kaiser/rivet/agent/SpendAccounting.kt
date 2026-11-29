package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderType

import java.util.Locale

/** Per-million-token list price. Small, static, and deliberately not a promise. */
data class ModelPricing(
    val inputPerMillionUsd: Double,
    val outputPerMillionUsd: Double,
    val cacheReadPerMillionUsd: Double = inputPerMillionUsd,
    val cacheWritePerMillionUsd: Double = inputPerMillionUsd,
)

object PricingTable {
    private val known = linkedMapOf(
        "gpt-4o-mini" to ModelPricing(0.15, 0.60),
        "gpt-4o" to ModelPricing(2.50, 10.00),
        "gpt-4.1-mini" to ModelPricing(0.40, 1.60),
        "gpt-4.1" to ModelPricing(2.00, 8.00),
        "o4-mini" to ModelPricing(1.10, 4.40),
        "claude-3-5-haiku" to ModelPricing(0.80, 4.00),
        "claude-3-5-sonnet" to ModelPricing(3.00, 15.00),
        "claude-3-7-sonnet" to ModelPricing(3.00, 15.00),
        "claude-sonnet-4" to ModelPricing(3.00, 15.00),
        "gemini-2.0-flash" to ModelPricing(0.10, 0.40),
        "gemini-1.5-pro" to ModelPricing(1.25, 5.00),
        "deepseek-chat" to ModelPricing(0.27, 1.10),
        "deepseek-reasoner" to ModelPricing(0.55, 2.19),
    )

    fun price(model: String): ModelPricing? {
        val normalized = model.lowercase(Locale.ROOT)
        return known.entries.firstOrNull { normalized.contains(it.key) }?.value
    }
}

/** Estimates the cost of disjoint provider usage buckets. */
object SpendAccounting {
    const val UNPRICED = "Unpriced model · USD spend unavailable"

    private data class Buckets(val input: Long, val read: Long, val write: Long, val output: Long)

    private fun buckets(usage: AgentUsage, type: ProviderType): Buckets {
        val input = usage.inputTokens
        val reportedRead = usage.cacheReadTokens ?: 0L
        val reportedWrite = usage.cacheCreationTokens ?: 0L
        val inputExcludesCache = type == ProviderType.Anthropic || input == null
        val read = if (inputExcludesCache) reportedRead else reportedRead.coerceAtMost(input ?: 0L)
        val write = if (inputExcludesCache) reportedWrite else reportedWrite.coerceAtMost((input ?: 0L) - read)
        val cold = if (inputExcludesCache) input ?: 0L else (input ?: 0L) - read - write
        val output = when (type) {
            ProviderType.Gemini -> (usage.outputTokens ?: 0L) + (usage.reasoningTokens ?: 0L)
            else -> usage.outputTokens ?: usage.reasoningTokens ?: 0L
        }
        return Buckets(cold, read, write, output)
    }

    fun tokens(usage: AgentUsage, type: ProviderType): Long = usage.totalTokens ?: buckets(usage, type).let {
        it.input + it.read + it.write + it.output
    }

    fun cost(usage: AgentUsage, pricing: ModelPricing?, type: ProviderType,
             userPricePerMillionUsd: Double? = null): Double? {
        val p = pricing ?: userPricePerMillionUsd?.let { ModelPricing(it, it * 2) } ?: return null
        val tokens = buckets(usage, type)
        return (tokens.input * p.inputPerMillionUsd + tokens.read * p.cacheReadPerMillionUsd +
            tokens.write * p.cacheWritePerMillionUsd + tokens.output * p.outputPerMillionUsd) / 1_000_000.0
    }

    fun estimateRange(pricing: ModelPricing?, inputTokens: LongRange, outputTokens: LongRange,
                      userPricePerMillionUsd: Double? = null): String {
        val p = pricing ?: userPricePerMillionUsd?.let { ModelPricing(it, it * 2) }
        if (p == null) return "unknown pricing"
        val low = (inputTokens.first * p.inputPerMillionUsd +
            outputTokens.first * p.outputPerMillionUsd) / 1_000_000.0
        val high = (inputTokens.last * p.inputPerMillionUsd +
            outputTokens.last * p.outputPerMillionUsd) / 1_000_000.0
        return "~$%.2f–$%.2f (estimate)".format(Locale.US, low, high)
    }

    fun liveLabel(costUsd: Double?): String? =
        costUsd?.takeIf { it > 0 }?.let { "$%.2f".format(Locale.US, it) }

    /**
     * A deliberately coarse token estimate used when a provider omits usage. Four
     * characters per token is the usual English/code rule of thumb; rounding up keeps
     * the estimate conservative.
     */
    fun estimatedUsage(inputChars: Long, outputChars: Long): AgentUsage {
        val input = ((inputChars.coerceAtLeast(0L) + 3L) / 4L).coerceAtLeast(1L)
        val output = ((outputChars.coerceAtLeast(0L) + 3L) / 4L).coerceAtLeast(1L)
        return AgentUsage(inputTokens = input, outputTokens = output,
            totalTokens = input + output)
    }
}

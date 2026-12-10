package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.ProviderType
import java.util.Locale

data class ModelPricing(
    val inputPerMillionUsd: Double,
    val outputPerMillionUsd: Double,
    val cacheReadPerMillionUsd: Double = inputPerMillionUsd,
    val cacheWritePerMillionUsd: Double = inputPerMillionUsd,
    val contextBands: List<Pair<Long, ModelPricing>> = emptyList(),
) {
    fun forPrompt(tokens: Long): ModelPricing = contextBands.lastOrNull { tokens >= it.first }?.second ?: this
}

object SpendAccounting {
    private val usdLabel = Regex("""<?\$[0-9]+\.[0-9]{2,4}""")
    fun visibleUsd(label: String?): String? = label?.takeIf(usdLabel::matches)

    private const val SUBTOTAL = "Known subtotal "
    private const val UNPRICED = " (some calls unpriced)"

    fun runLabel(cost: Double, hasPriced: Boolean, hasUnpriced: Boolean): String? {
        if (!hasPriced) return null
        val amount = liveLabel(cost) ?: "$0.00"
        return if (hasUnpriced) "$SUBTOTAL$amount$UNPRICED" else amount
    }

    fun footerText(label: String?): String? = when {
        label == null -> null
        label == "$0.00" -> "Free ($0.00)"
        visibleUsd(label) != null -> "Estimated run cost $label"
        label.startsWith(SUBTOTAL) && label.endsWith(UNPRICED) &&
            visibleUsd(label.removePrefix(SUBTOTAL).removeSuffix(UNPRICED)) != null -> label
        else -> null
    }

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
        val tokens = buckets(usage, type)
        val p = pricing?.forPrompt(tokens.input + tokens.read + tokens.write)
            ?: userPricePerMillionUsd?.let { ModelPricing(it, it * 2) } ?: return null
        if ((usage == AgentUsage() || (usage.totalTokens ?: 0L) > 0) && tokens == Buckets(0, 0, 0, 0) &&
            (p.inputPerMillionUsd > 0 || p.outputPerMillionUsd > 0 ||
                p.cacheReadPerMillionUsd > 0 || p.cacheWritePerMillionUsd > 0)) return null
        return (tokens.input * p.inputPerMillionUsd + tokens.read * p.cacheReadPerMillionUsd +
            tokens.write * p.cacheWritePerMillionUsd + tokens.output * p.outputPerMillionUsd) / 1_000_000.0
    }

    fun estimateRange(pricing: ModelPricing?, inputTokens: LongRange, outputTokens: LongRange,
                      userPricePerMillionUsd: Double? = null): String? {
        val p = pricing ?: userPricePerMillionUsd?.let { ModelPricing(it, it * 2) } ?: return null
        val lowRate = p.forPrompt(inputTokens.first)
        val highRate = p.forPrompt(inputTokens.last)
        val low = (inputTokens.first * lowRate.inputPerMillionUsd +
            outputTokens.first * lowRate.outputPerMillionUsd) / 1_000_000.0
        val high = (inputTokens.last * highRate.inputPerMillionUsd +
            outputTokens.last * highRate.outputPerMillionUsd) / 1_000_000.0
        return "~$%.2f–$%.2f (estimate)".format(Locale.US, low, high)
    }

    fun liveLabel(costUsd: Double?): String? =
        costUsd?.takeIf { it > 0 }?.let {
            when {
                it < 0.0001 -> "<$0.0001"
                it < 0.005 -> "$%.4f".format(Locale.US, it)
                else -> "$%.2f".format(Locale.US, it)
            }
        }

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

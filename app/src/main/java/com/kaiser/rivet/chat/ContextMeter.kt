package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.footerWindow
import java.util.Locale
import kotlin.math.roundToInt

data class ContextMeterReading(
    val providerId: String,
    val model: String,
    val endpoint: String,
    val reasoning: ReasoningLevel,
    val usedTokens: Long,
    val contextWindow: Int,
    val estimatedWindow: Boolean,
) {
    val windowKnown: Boolean get() = !estimatedWindow
    val percent: Int? get() = if (windowKnown) contextPercent(usedTokens, contextWindow) else null

    internal fun matches(config: ProviderConfig): Boolean =
        providerId == config.id && model == config.model && endpoint == config.baseUrl &&
            reasoning == config.reasoning && contextWindow.takeIf { windowKnown } == config.footerWindow()
}

internal fun contextReading(config: ProviderConfig, tokens: Long): ContextMeterReading {
    val window = config.footerWindow()
    return ContextMeterReading(config.id, config.model, config.baseUrl, config.reasoning, tokens,
        window ?: 0, window == null)
}

internal fun compactTokenCount(tokens: Long): String = when {
    tokens >= 1_000_000 -> "%.2f".format(Locale.US, tokens / 1_000_000.0).trimEnd('0').trimEnd('.') + "M"
    tokens >= 10_000 -> "%.0fk".format(Locale.US, tokens / 1_000.0)
    else -> tokens.toString()
}

internal fun contextPercent(usedTokens: Long, contextWindow: Int): Int =
    (usedTokens.coerceAtLeast(0L).toDouble() / contextWindow.coerceAtLeast(1) * 100)
        .coerceIn(0.0, 100.0).roundToInt()

internal fun contextReadingForRequest(config: ProviderConfig, request: AgentRequest): ContextMeterReading =
    contextReading(config, ContextBudget.estimateRequestTokens(request.forContextWindow(config)))

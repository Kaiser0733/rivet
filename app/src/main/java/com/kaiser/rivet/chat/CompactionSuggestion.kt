package com.kaiser.rivet.chat

internal const val COMPACTION_SUGGEST_PERCENT = 80

/** Plain advice before the context window or a known provider TPM budget runs out. */
internal fun compactionSuggestion(reading: ContextMeterReading?, tokenLimitPerMinute: Long?): String? {
    val used = reading?.usedTokens ?: return null
    if (used <= 0L) return null
    val percent = reading.percent
    val context = if (percent != null && percent >= COMPACTION_SUGGEST_PERCENT) {
        "Context is $percent% full. Compact before the next long reply."
    } else null
    val limit = tokenLimitPerMinute?.takeIf { it > 0L }
    val rate = if (limit != null && used * 5 >= limit * 2) {
        "Next request is about ${compactTokenCount(used)} tokens of the provider's " +
            "${compactTokenCount(limit)}/min limit. Compact to send fewer tokens."
    } else null
    return listOfNotNull(context, rate).joinToString(" ").takeIf { it.isNotBlank() }
}

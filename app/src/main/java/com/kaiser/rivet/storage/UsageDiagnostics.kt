package com.kaiser.rivet.storage

/** Only counts are exported; provider prompts, keys, headers and project data never enter this text. */
fun SessionUsage.diagnostics(): String = buildString {
    fun count(label: String, value: Long?) { append(label).append(": ").append(value?.toString() ?: "Not reported").append('\n') }
    plan?.let { appendLine(it.diagnostics()) }
    append("Provider-reported counts; unreported values are omitted from totals.\n")
    append("Input categories differ by provider. Cached input may already be included in raw input; these values are not added together.\n\n")
    append(if (plan == null) "All requests" else "Saved responses")
        .append(" (including compaction and titles): ").append(reportedRequests + unknownRequests).append('\n')
    append("Requests without reported context input: ").append(unknownRequests).append('\n')
    count("Raw input", reportedInputTokens)
    count("Output", reportedOutputTokens)
    count("Cache read", cacheReadTokens)
    count("Cache creation/write", cacheCreationTokens)
    count("Reasoning", reasoningTokens)
    count("Context input", contextInputTokens)
    count("Total", totalTokens)
    append("\nTitle-generation requests: ").append(titleRequests).append('\n')
    append("\nCompaction requests: ").append(compactionRequests).append('\n')
    append("Compaction requests without reported context input: ").append(compactionUnknownRequests).append('\n')
    count("Compaction input", compaction?.inputTokens)
    count("Compaction output", compaction?.outputTokens)
    count("Compaction cache read", compaction?.cacheReadTokens)
    count("Compaction cache creation/write", compaction?.cacheCreationTokens)
    append(if (plan == null) "\nLatest request: " else "\nLatest saved response: ")
        .append(if (latestIsCompaction) "Compaction" else if (latestIsTitle) "Title generation" else "Conversation").append('\n')
    count("Latest input", latestUsage?.inputTokens)
    count("Latest output", latestUsage?.outputTokens)
    count("Latest cache read", latestUsage?.cacheReadTokens)
    count("Latest cache creation/write", latestUsage?.cacheCreationTokens)
    count("Latest reasoning", latestUsage?.reasoningTokens)
    val audit = turns.takeLast(8)
    if (audit.isNotEmpty()) {
        append("\nPer-turn cache (recent):\n")
        for (turn in audit) {
            append("- ").append(turn.turnId.take(12)).append(" · ").append(turn.requests).append(" request(s)")
            if (turn.inputTokens != null && turn.cacheReadTokens != null) {
                append(" · input ").append(turn.inputTokens)
                append(" · cached ").append(turn.cacheReadTokens)
                append(" · uncached ").append(turn.uncachedTokens ?: 0)
            } else {
                append(" · cache tokens not reported")
            }
            append(" · prefix ")
            if (turn.prefixChanged) append("changed: ").append(turn.prefixChange ?: "unknown")
            else append(turn.prefixChange ?: "stable")
            append(" · hash ").append(turn.prefixHash?.take(12) ?: "not recorded")
            append('\n')
        }
    }
}

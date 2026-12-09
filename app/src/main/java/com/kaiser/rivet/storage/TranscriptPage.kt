package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole

internal const val TRANSCRIPT_PAGE_SIZE = 100

data class TranscriptPage(
    val messages: List<AgentMessage>,
    val olderCursor: Long?,
    val newerCursor: Long?,
    val trailingReceipt: AgentMessage? = null,
) {
    internal fun displayMessages(): List<AgentMessage> = trailingReceipt?.let { messages + it } ?: messages
}

// Goal rounds are model prompts too, but they must not displace what the person sent.
internal fun AgentMessage.isComposerPrompt() =
    role == AgentRole.User && internalContext == null && goalRound == null

internal fun List<AgentMessage>.anchoredTail(): List<AgentMessage> {
    if (size <= TRANSCRIPT_PAGE_SIZE) return this
    val start = size - TRANSCRIPT_PAGE_SIZE
    val anchor = indexOfLast { it.isComposerPrompt() }
    return if (anchor in 0 until start) listOf(this[anchor]) + takeLast(TRANSCRIPT_PAGE_SIZE - 1)
        else takeLast(TRANSCRIPT_PAGE_SIZE)
}

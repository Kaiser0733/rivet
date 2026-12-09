package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.isTranscriptEvent
import com.kaiser.rivet.storage.TRANSCRIPT_PAGE_SIZE
import com.kaiser.rivet.storage.isComposerPrompt

internal fun ChatUiState.appendTranscript(message: AgentMessage): ChatUiState {
    if (!message.isTranscriptEvent()) return this
    if (messages.size < TRANSCRIPT_PAGE_SIZE) return copy(messages = messages + message)
    // The anchor and the contiguous tail share one budget. Evict beside the anchor, not through it.
    val keepFirst = messages.first().isComposerPrompt() && !message.isComposerPrompt() &&
        (1 until messages.size).none { messages[it].isComposerPrompt() }
    val drop = if (keepFirst) 1 else 0
    val next = messages.toMutableList().apply { removeAt(drop); add(message) }
    val reasoning = messageReasoning.withoutIndex(drop)
    val durations = if (messages[drop].role == AgentRole.User)
        turnDurationsMs.withoutIndex(if (keepFirst) 1 else 0) else turnDurationsMs
    return copy(messages = next, hasOlderMessages = true, messageReasoning = reasoning, turnDurationsMs = durations)
}

private fun <T> Map<Int, T>.withoutIndex(drop: Int): Map<Int, T> = if (isEmpty()) this else buildMap {
    for ((index, value) in this@withoutIndex) {
        if (index != drop) put(if (index < drop) index else index - 1, value)
    }
}

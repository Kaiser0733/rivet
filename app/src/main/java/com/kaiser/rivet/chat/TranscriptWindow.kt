package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.isTranscriptEvent
import com.kaiser.rivet.storage.TranscriptPage

internal fun ChatUiState.appendTranscript(message: AgentMessage): ChatUiState =
    if (message.isTranscriptEvent()) copy(messages = messages + message) else this

internal fun ChatUiState.prependTranscript(page: TranscriptPage): ChatUiState {
    val count = page.messages.size
    val turns = page.messages.count { it.role == AgentRole.User }
    return copy(
        messages = if (count == 0) messages else page.messages + messages,
        transcriptStart = transcriptStart - count,
        transcriptPriorTurns = transcriptPriorTurns - turns,
        transcriptCursor = page.olderCursor,
        hasOlderMessages = page.olderCursor != null,
        messageReasoning = messageReasoning.mapKeys { it.key + count },
        turnDurationsMs = turnDurationsMs.mapKeys { it.key + turns },
    )
}

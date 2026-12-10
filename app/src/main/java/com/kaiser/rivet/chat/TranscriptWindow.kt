package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.isTranscriptEvent
import com.kaiser.rivet.storage.TranscriptPage

// A late notice can belong before an already displayed user. Only those reordered slots need aliases.
private class AnchoredMessages(private val rows: List<AgentMessage>, val aliases: Map<Long, Long>) :
    AbstractList<AgentMessage>(), RandomAccess {
    override val size get() = rows.size
    override fun get(index: Int) = rows[index]
}

private val List<AgentMessage>.aliases get() = (this as? AnchoredMessages)?.aliases.orEmpty()
private fun List<AgentMessage>.withKeys(keys: Map<Long, Long>) = if (keys.isEmpty()) this else AnchoredMessages(this, keys)

internal fun List<AgentMessage>.addTranscriptRows(rows: List<AgentMessage>) = (this + rows).withKeys(aliases)

internal fun ChatUiState.transcriptKey(index: Int): Long {
    val ordinal = transcriptStart + index
    return messages.aliases[ordinal] ?: ordinal
}

internal fun ChatUiState.appendTranscript(message: AgentMessage): ChatUiState =
    if (message.isTranscriptEvent()) copy(messages = (messages + message).withKeys(messages.aliases)) else this

internal fun ChatUiState.insertTranscriptBefore(message: AgentMessage, before: AgentMessage?): ChatUiState {
    if (!message.isTranscriptEvent()) return this
    val at = if (before == null) -1 else messages.indexOfLast { it === before }
    if (at < 0) return appendTranscript(message)
    val aliases = messages.aliases.toMutableMap()
    aliases[transcriptStart + at] = transcriptStart + messages.size
    for (i in at..messages.lastIndex) {
        val position = transcriptStart + i + 1
        val key = transcriptKey(i)
        if (key == position) aliases.remove(position) else aliases[position] = key
    }
    return copy(
        messages = messages.toMutableList().apply { add(at, message) }.withKeys(aliases),
        messageReasoning = messageReasoning.mapKeys { if (it.key >= at) it.key + 1 else it.key },
    )
}

internal fun ChatUiState.prependTranscript(page: TranscriptPage): ChatUiState {
    val count = page.messages.size
    val turns = page.messages.count { it.role == AgentRole.User }
    return copy(
        messages = if (count == 0) messages else (page.messages + messages).withKeys(messages.aliases),
        transcriptStart = transcriptStart - count,
        transcriptPriorTurns = transcriptPriorTurns - turns,
        transcriptCursor = page.olderCursor,
        hasOlderMessages = page.olderCursor != null,
        messageReasoning = messageReasoning.mapKeys { it.key + count },
        turnDurationsMs = turnDurationsMs.mapKeys { it.key + turns },
    )
}

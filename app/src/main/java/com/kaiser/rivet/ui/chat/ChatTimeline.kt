package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.agent.AgentActivityGroup
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.alarm.alarmBubble

internal fun storedReasoning(message: AgentMessage, live: String?): String? =
    live?.takeIf { it.isNotBlank() } ?: message.reasoning?.text?.takeIf { it.isNotBlank() }

/**
 * Rendering-only projection of the raw activity timeline into display entries.
 * Model answer text stays outside the turn fold; reasoning and tool rows are process
 * entries owned by their turn's real message so they page and collapse with that turn.
 * Entry order is process-before-answer for each original message so an expanded fold
 * sits above the answer it explains.
 */
internal fun foldTimelineEntries(
    messages: List<AgentMessage>,
    raw: List<Pair<Int, AgentConversationItem>>,
    eventId: (Int) -> Long,
    reasoningAt: (Int, AgentMessage) -> String?,
): List<TimelineDisplayEntry> {
    val out = mutableListOf<TimelineDisplayEntry>()
    var i = 0
    while (i < raw.size) {
        val index = raw[i].first
        var end = i + 1
        while (end < raw.size && raw[end].first == index) end++
        val items = raw.subList(i, end).map { it.second }
        val id = eventId(index)
        val message = messages.getOrNull(index)
        if (message != null && message.role == AgentRole.Assistant) {
            val thought = reasoningAt(index, message)?.takeIf { it.isNotBlank() }
            var activitySeen = false
            val answerText = items.filterIsInstance<AgentConversationItem.Message>()
                .lastOrNull { it.message.text.isNotBlank() }
            for (item in items) {
                if (item is AgentConversationItem.Activity) {
                    activitySeen = true
                    out += TimelineDisplayEntry(
                        item = item,
                        messageIndex = index,
                        eventId = id,
                        standaloneThinking = if (message.toolCalls.isNotEmpty()) thought else null,
                    )
                } else if (item is AgentConversationItem.SystemNotice) {
                    out += TimelineDisplayEntry(item, index, id, standaloneThinking = null)
                }
            }
            if (thought != null && !activitySeen) {
                val group = AgentActivityGroup("thinking-$id", "Analysis", emptyList())
                out += TimelineDisplayEntry(
                    item = AgentConversationItem.Activity(group),
                    messageIndex = index,
                    eventId = id,
                    standaloneThinking = thought,
                )
            }
            if (answerText != null) {
                // Reasoning belongs to the process fold, never to the answer bubble.
                val answer = answerText.message.copy(reasoning = null)
                out += TimelineDisplayEntry(
                    item = AgentConversationItem.Message(answer),
                    messageIndex = index,
                    eventId = id,
                    standaloneThinking = null,
                )
            }
        } else {
            for (item in items) out += TimelineDisplayEntry(
                item = item,
                messageIndex = index,
                eventId = id,
                standaloneThinking = null,
            )
        }
        i = end
    }
    return assignPagingOwners(out)
}

private fun TimelineDisplayEntry.startsTurn(): Boolean = when (val entry = item) {
    is AgentConversationItem.Message ->
        entry.message.role == AgentRole.User || entry.message.alarmBubble() != null
    else -> false
}

private fun TimelineDisplayEntry.isRealMessage(): Boolean = when (val entry = item) {
    is AgentConversationItem.Message -> entry.message.alarmBubble() == null && (
        entry.message.role == AgentRole.User ||
            (entry.message.role == AgentRole.Assistant && entry.message.text.isNotBlank())
        )
    else -> false
}

private fun assignPagingOwners(entries: List<TimelineDisplayEntry>): List<TimelineDisplayEntry> {
    if (entries.isEmpty()) return entries
    val result = entries.toMutableList()
    var start = 0
    while (start < entries.size) {
        var end = start + 1
        while (end < entries.size && !entries[end].startsTurn()) end++
        val owner = (end - 1 downTo start).firstOrNull { entries[it].isRealMessage() }
            ?.let { entries[it].eventId }
        if (owner != null) {
            for (k in start until end) {
                if (result[k].item is AgentConversationItem.Activity && result[k].pagingOwner == null) {
                    result[k] = result[k].copy(pagingOwner = owner)
                }
            }
        }
        start = end
    }
    return result
}

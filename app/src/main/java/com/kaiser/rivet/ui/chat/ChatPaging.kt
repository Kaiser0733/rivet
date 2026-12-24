package com.kaiser.rivet.ui.chat

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import com.kaiser.rivet.agent.AgentConversationItem
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.alarm.alarmBubble

internal const val CHAT_PAGE_SIZE = 8

internal data class ChatPagingKey(val eventId: Long, val activity: Boolean)

internal data class ChatPagingWindow(
    val pageSize: Int = CHAT_PAGE_SIZE,
    /** Oldest pageable entry the reader explicitly revealed; null follows the latest page. */
    val pinnedStart: ChatPagingKey? = null,
)

internal data class ChatPagingPlan<T>(
    val visible: List<T>,
    val hiddenOlder: Int,
    val canLoadOlder: Boolean,
    val oldestVisiblePageableKey: ChatPagingKey?,
    val windowAfterLoadEarlier: ChatPagingWindow,
)

internal data class ChatPagingAnchor(val keys: List<String>, val offset: Int)

/**
 * Only real chat messages (user inputs and model answer text) consume page slots.
 * Think/tool process rows never count: they carry their turn's owner event id with
 * [ChatPagingKey.activity] set and ride along only when that turn is in the window.
 * Alarm bubbles and system notices remain always-visible metadata.
 */
internal fun TimelineDisplayEntry.chatPagingKey(): ChatPagingKey? = when (val entry = item) {
    is AgentConversationItem.Activity -> pagingOwner?.let { ChatPagingKey(it, true) }
    is AgentConversationItem.SystemNotice -> null
    is AgentConversationItem.Message -> when {
        entry.message.alarmBubble() != null -> null
        entry.message.role == AgentRole.User -> ChatPagingKey(eventId, false)
        entry.message.role == AgentRole.Assistant && entry.message.text.isNotBlank() ->
            ChatPagingKey(eventId, false)
        else -> pagingOwner?.let { ChatPagingKey(it, true) }
    }
}

internal fun <T> chatPagingPlan(
    entries: List<T>,
    key: (T) -> ChatPagingKey?,
    window: ChatPagingWindow = ChatPagingWindow(),
    hasOlderPages: Boolean = false,
): ChatPagingPlan<T> {
    val pageSize = window.pageSize.coerceAtLeast(1)
    val keys = entries.map(key)
    val pageable = keys.mapIndexedNotNull { index, value ->
        value?.takeUnless { it.activity }?.let { index to it }
    }
    val pinIndex = window.pinnedStart?.let { pinned ->
        pageable.indexOfFirst { it.second == pinned }.takeIf { it >= 0 }
    }
    val start = pinIndex ?: (pageable.size - pageSize).coerceAtLeast(0)
    val visibleEventIds = pageable.drop(start).mapTo(hashSetOf()) { it.second.eventId }
    val visible = entries.filterIndexed { index, _ ->
        val key = keys[index]
        key == null || key.eventId in visibleEventIds
    }
    val earlierStart = (start - pageSize).coerceAtLeast(0)
    val nextWindow = when {
        earlierStart < start -> ChatPagingWindow(pageSize, pageable[earlierStart].second)
        pinIndex == null -> ChatPagingWindow(pageSize, null)
        else -> window.copy(pageSize = pageSize)
    }
    return ChatPagingPlan(
        visible = visible,
        hiddenOlder = start,
        canLoadOlder = start > 0 || hasOlderPages,
        oldestVisiblePageableKey = pageable.getOrNull(start)?.second,
        windowAfterLoadEarlier = nextWindow,
    )
}

/** Finds the old anchor row by key in the rebuilt rows list, preserving the same line. */
internal fun chatPagingAnchorIndex(anchorKeys: List<String>, rowKeys: List<String>): Int? {
    for (key in anchorKeys) {
        val index = rowKeys.indexOf(key)
        if (index >= 0) return index
    }
    return null
}

internal val ChatPagingWindowSaver: Saver<ChatPagingWindow, Any> = mapSaver(
    save = { window ->
        buildMap {
            put("pageSize", window.pageSize)
            window.pinnedStart?.let { pinned ->
                put("eventId", pinned.eventId)
                put("activity", pinned.activity)
            }
        }
    },
    restore = { saved ->
        val pageSize = saved["pageSize"] as? Int ?: CHAT_PAGE_SIZE
        val pinned = (saved["eventId"] as? Long)?.let {
            ChatPagingKey(it, saved["activity"] as? Boolean ?: false)
        }
        ChatPagingWindow(pageSize, pinned)
    },
)

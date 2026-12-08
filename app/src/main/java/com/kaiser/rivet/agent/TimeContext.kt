package com.kaiser.rivet.agent

import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** The per-turn clock line. Time is intentionally not part of the superseding snapshot. */
internal object TimeContext {
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")

    fun line(clock: Clock = Clock.systemDefaultZone()): String {
        val now = ZonedDateTime.now(clock)
        return "Current time: ${now.format(format)} (${now.zone.id})."
    }

    fun insert(messages: List<AgentMessage>, clock: Clock = Clock.systemDefaultZone(),
               beforeText: String? = null): List<AgentMessage> {
        val user = if (beforeText != null) messages.lastOrNull {
            it.role == AgentRole.User && it.text == beforeText
        } else messages.lastOrNull { it.role == AgentRole.User && it.internalContext == null }
        return insertBefore(messages, line(clock), user)
    }

    fun insertBefore(messages: List<AgentMessage>, line: String, user: AgentMessage?): List<AgentMessage> {
        val index = messages.indexOfLast { it === user }.takeIf { it >= 0 } ?: messages.size
        return messages.take(index) + AgentMessage.user(line) + messages.drop(index)
    }
}

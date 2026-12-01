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
        val line = AgentMessage.user(line(clock))
        val index = if (beforeText != null) messages.indexOfLast {
            it.role == AgentRole.User && it.text == beforeText
        } else messages.indexOfLast { it.role == AgentRole.User && it.internalContext == null }
        if (index < 0) return messages + line
        return messages.take(index) + line + messages.drop(index)
    }
}

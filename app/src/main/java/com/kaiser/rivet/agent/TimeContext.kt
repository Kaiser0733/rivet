package com.kaiser.rivet.agent

import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal object TimeContext {
    const val KIND = "clock"
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")

    fun line(clock: Clock = Clock.systemDefaultZone()): String {
        val now = ZonedDateTime.now(clock)
        return "Current time: ${now.format(format)} (${now.zone.id})."
    }

    fun event(line: String = TimeContext.line(), workspaceId: String? = null): AgentMessage =
        InternalContext.boundedEvent(KIND, line, workspaceId, 192)

    fun insert(messages: List<AgentMessage>, clock: Clock = Clock.systemDefaultZone(),
               beforeText: String? = null): List<AgentMessage> {
        val user = if (beforeText != null) messages.lastOrNull {
            it.isHumanUserTurn && it.text == beforeText
        } else messages.lastOrNull { it.isHumanUserTurn }
        return insertBefore(messages, line(clock), user)
    }

    fun insertBefore(messages: List<AgentMessage>, line: String, user: AgentMessage?): List<AgentMessage> {
        val index = messages.indexOfLast { it === user }.takeIf { it >= 0 } ?: messages.size
        val reading = attributedMessage(InternalContext.clampUtf8(line, 192), MessageProvenance.Observation)
        return messages.take(index) + reading + messages.drop(index)
    }
}

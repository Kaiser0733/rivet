package com.kaiser.rivet.agent

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal object TimeContext {
    const val KIND = "clock"
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
    private val minute = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
    private val stamp = Regex("""\b\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z\b""")
    private const val SKEW = "Device clock moved backward. Session time floor: "
    private val temporal = Regex(
        """(?i)\b(?:time|today|tonight|tomorrow|yesterday|date|clock|deadline|alarm|remind(?:er)?|schedule(?:d)?|minutes?|hours?|seconds?|elapsed|timezone|midnight|noon)\b|\b\d{1,2}:\d{2}\b"""
    )

    // A session clock is an ordering aid, not a new source of wall time for Android alarms.
    // Only app-owned observations qualify; never parse a human, project, tool or archive date.
    private fun reading(text: String): Long? = runCatching {
        if (text.startsWith(SKEW)) return@runCatching Instant.parse(
            text.removePrefix(SKEW).substringBefore(' ')).toEpochMilli()
        if (!text.startsWith("Current time: ")) return@runCatching null
        val local = LocalDateTime.parse(text.removePrefix("Current time: ").take(16), minute)
        val zone = ZoneId.of(text.substringAfterLast(" (").substringBefore(")."))
        val earlier = local.atZone(zone)
        val later = earlier.withLaterOffsetAtOverlap()
        val date = if (earlier != later && later.format(format) == text.substringAfter(": ").substringBefore(" ("))
            later else earlier
        date.toInstant().toEpochMilli()
    }.getOrNull()

    private fun previous(messages: List<AgentMessage>, workspace: String?, kind: String): String? =
        messages.asReversed().firstNotNullOfOrNull { message ->
            message.internalContext?.takeIf { it.kind == kind && it.workspaceId == workspace }
                ?.let { message.validatedContext()?.content }
        }

    private fun floor(messages: List<AgentMessage>, workspace: String?, prior: String?): Long {
        val header = previous(messages, workspace, RuntimeSnapshot.KIND)?.substringBefore('\n').orEmpty()
        val runtime = stamp.find(header)?.value?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        return maxOf(runtime ?: Long.MIN_VALUE, prior?.let(::reading) ?: Long.MIN_VALUE)
    }

    fun observedAt(messages: List<AgentMessage>, workspace: String?,
                   clock: Clock = Clock.systemDefaultZone()): Long =
        maxOf(clock.millis(), floor(messages, workspace, previous(messages, workspace, KIND)))

    /** Called on admission of a new turn only. Retries reuse the persisted observation. */
    fun admit(messages: List<AgentMessage>, workspace: String?, prompt: String,
              clock: Clock = Clock.systemDefaultZone()): AgentMessage? {
        val prior = previous(messages, workspace, KIND)
        val lower = floor(messages, workspace, prior)
        val now = clock.instant()
        if (now.toEpochMilli() < lower) {
            val warning = SKEW + Instant.ofEpochMilli(lower) + " (not live wall time). Verify deadlines."
            return if (prior == warning) null else event(warning, workspace)
        }
        val pinned = Clock.fixed(now, clock.zone)
        val line = line(pinned)
        if (line == prior) return null
        // Do not inject a new minute on every ordinary send. The first, local-day and
        // time-zone boundaries, clock recovery, and explicit time questions are meaningful.
        if (prior != null && !prior.startsWith(SKEW) && reading(prior) != null &&
            prior.take(24) == line.take(24) && prior.substringAfterLast(" (") == line.substringAfterLast(" (") &&
            !temporal.containsMatchIn(prompt)) return null
        return event(line, workspace)
    }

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

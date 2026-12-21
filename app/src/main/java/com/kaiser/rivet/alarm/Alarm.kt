package com.kaiser.rivet.alarm

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.validatedContext
import java.time.Instant
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

internal const val ALARM_CONTEXT = "model_alarm"
internal const val DAY = 86_400_000L
internal const val MAX_WAKE_RETRIES = 2
internal const val WAKE_RETRY_DELAY_MS = 60_000L
private const val NOTE = "Model's own note: "
private const val LANDED = "Landed at: "
private const val RETRY_PREFIX = "This is automatic retry"

internal data class AlarmBubble(val time: String?, val text: String, val retry: Boolean = false)

internal fun AgentMessage.alarmBubble(): AlarmBubble? {
    val event = validatedContext()?.takeIf { it.kind == ALARM_CONTEXT } ?: return null
    val note = event.content.substringAfter("\n$NOTE", "")
    val text = runCatching { Json.decodeFromString<String>(note) }.getOrNull() ?: return null
    val time = event.content.lineSequence().firstOrNull { it.startsWith(LANDED) }
        ?.removePrefix(LANDED)?.toLongOrNull()?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        }
    return AlarmBubble(time, text, event.content.lineSequence().any { it.startsWith(RETRY_PREFIX) })
}

@Serializable
internal data class AlarmPermit(
    val session: String,
    val route: ComposerRoutePin,
    val workspace: String?,
    val prompt: String,
    val mode: AutonomyMode,
    val generation: String = UUID.randomUUID().toString(),
)

internal fun alarmJobId(id: String) = 0x40000000 or (id.hashCode() and 0x0fffffff)

@Serializable
internal data class AlarmTicket(
    val permit: AlarmPermit,
    val due: Long,
    val zone: String,
    val message: String,
    val access: String,
    val goal: String?,
    val round: Int?,
    val probe: Boolean = false,
    val id: String = UUID.randomUUID().toString(),
    val retryOf: String? = null,
    val retryAttempt: Int = 0,
) {
    val session get() = permit.session
    val jobId get() = alarmJobId(id)
    val timeLabel get() = Instant.ofEpochMilli(due).atZone(ZoneId.of(zone))
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss XXX"))

    fun event(at: Long, previousInterrupted: Boolean = false): AgentMessage {
        val delay = ((at - due) / 1000).coerceAtLeast(0)
        val history = when {
            retryAttempt > 0 -> "$RETRY_PREFIX $retryAttempt of the earlier alarm. Its earlier work may be half-done; check what already happened before repeating it.\n"
            previousInterrupted -> "A previous alarm wake was interrupted before its reply was saved. Its earlier work may be half-done; check before repeating it.\n"
            else -> ""
        }
        val text = "AI alarm · $timeLabel · ${delay}s late\n$LANDED$at\n" + history +
            "Tools and approval modes are the same as a normal turn.\n" +
            "$NOTE${JsonPrimitive(message)}"
        return InternalContext(kind = ALARM_CONTEXT, workspaceId = permit.workspace,
            content = text, digest = InternalContext.digest(text)).event()
    }
}

internal enum class AlarmPhase { Pending, Claimed, Completed, Blocked, Unknown, Cancelled }

@Serializable
internal data class AlarmRecovery(
    val ticket: AlarmTicket,
    val phase: AlarmPhase,
    val updated: Long = 0,
    val result: String = "",
    val process: String? = null,
    val receipt: AlarmReceipt = AlarmReceipt(),
    val openSettings: Boolean = false,
)

@Serializable
internal data class AlarmSlot(
    val permit: AlarmPermit,
    val ticket: AlarmTicket? = null,
    val phase: AlarmPhase? = null,
    val updated: Long = 0,
    val result: String = "",
    val process: String? = null,
    val receipt: AlarmReceipt = AlarmReceipt(),
    val openSettings: Boolean = false,
    val successor: AlarmTicket? = null,
    val successorReceipt: AlarmReceipt = AlarmReceipt(),
    val recoveries: List<AlarmRecovery> = emptyList(),
    val retry: AlarmTicket? = null,
    val retryReceipt: AlarmReceipt = AlarmReceipt(),
    val retryCount: Int = 0,
) {
    val pending get() = ticket?.takeIf { phase == AlarmPhase.Pending }
    val live get() = phase == AlarmPhase.Pending || phase == AlarmPhase.Claimed
    /** A ticket that is either the slot's pending wake or an armed successor/retry. */
    fun awaiting(ticket: AlarmTicket) = pending == ticket || successor == ticket || retry == ticket
}

internal fun GoalDocument.alarmStamp(): String =
    InternalContext.digest(listOf(id, sessionId, workspaceId, setOn, state.name, maxRounds, text)
        .joinToString("") { "${it.toString().length}:$it" })

internal object AlarmTime {
    private val relative = Regex("""(\d{1,6})\s*(m|min|mins|minutes?|h|hr|hrs|hours?|d|days?)""")
    private val clock = Regex("""(\d{1,2}):(\d\d)\s*(am|pm)?""")

    fun parse(raw: String, now: Long, zone: ZoneId): Long? {
        val input = raw.trim().lowercase()
        val duration = relative.matchEntire(input)
        val time = clock.matchEntire(input)
        val due = when {
            duration != null -> {
                val unit = when (duration.groupValues[2].first()) {
                    'm' -> 60_000L
                    'h' -> 3_600_000L
                    else -> DAY
                }
                now + duration.groupValues[1].toLong() * unit
            }
            time != null -> {
                val hour = time.groupValues[1].toInt()
                val minute = time.groupValues[2].toInt()
                val half = time.groupValues[3]
                if (minute > 59 || hour > 23 || half.isNotEmpty() && hour !in 1..12) return null
                val h = if (half.isEmpty()) hour else hour % 12 + if (half == "pm") 12 else 0
                val local = Instant.ofEpochMilli(now).atZone(zone)
                val target = LocalTime.of(h, minute)
                val date = if (target > local.toLocalTime()) local.toLocalDate() else local.toLocalDate().plusDays(1)
                val whenLocal = date.atTime(target)
                // A skipped or repeated local hour needs an explicit date and offset.
                val offset = zone.rules.getValidOffsets(whenLocal).singleOrNull() ?: return null
                whenLocal.toInstant(offset).toEpochMilli()
            }
            else -> runCatching { OffsetDateTime.parse(raw.trim()).toInstant().toEpochMilli() }.getOrNull()
                ?: return null
        }
        return due.takeIf { it in now + 60_000L..now + 30 * DAY }
    }
}

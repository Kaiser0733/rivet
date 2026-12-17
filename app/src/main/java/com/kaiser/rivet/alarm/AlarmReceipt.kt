package com.kaiser.rivet.alarm

import kotlinx.serialization.Serializable

internal enum class AlarmSignal { Exact, Inexact, JobOnly }

internal fun alarmTimingAdvice(signal: AlarmSignal?): String = when (signal) {
    AlarmSignal.Exact -> "Exact timer requested. Android can still delay it while idle."
    AlarmSignal.Inexact -> "Android only scheduled an approximate timer. Check Alarms & reminders in Android settings if timing matters."
    AlarmSignal.JobOnly -> "No timer was set. Android will try the saved background job when it can."
    null -> "Android controls when it can wake."
}

@Serializable
internal data class AlarmReceipt(
    val signal: AlarmSignal? = null,
    val timerAt: Long? = null,
    val expedited: Boolean = false,
    val jobAt: Long? = null,
    val offline: Boolean = false,
    val claimedAt: Long? = null,
    val providerAt: Long? = null,
    val responseAt: Long? = null,
    val replyAt: Long? = null,
    val claimEventId: Long? = null,
    val replyEventId: Long? = null,
    val calls: Int = 0,
    val returned: Int = 0,
    val stop: String? = null,
    val stopSdk: Int? = null,
) {
    fun provider(answered: Boolean, now: Long) = if (answered) {
        copy(responseAt = now, returned = returned + 1)
    } else {
        copy(providerAt = providerAt ?: now, calls = calls + 1)
    }

    fun describe(due: Long): String = buildString {
        fun stamp(name: String, at: Long?) {
            if (at != null) append(" $name+${(at - due).coerceAtLeast(0) / 1000}s")
        }
        signal?.let { append(" armed=${it.name}") }
        stamp("timer", timerAt)
        if (expedited) append(" expedited")
        stamp("job", jobAt)
        if (offline) append(" offline")
        stamp("claim", claimedAt)
        stamp("provider", providerAt)
        stamp("response", responseAt)
        stamp("reply", replyAt)
        if (calls > 0) append(" calls=$calls returned=$returned")
        stop?.let { append(" stop=$it") }
    }
}

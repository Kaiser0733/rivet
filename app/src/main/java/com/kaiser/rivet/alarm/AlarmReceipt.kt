package com.kaiser.rivet.alarm

import kotlinx.serialization.Serializable

internal enum class AlarmSignal { Exact, Inexact, JobOnly }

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
) {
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
    }
}

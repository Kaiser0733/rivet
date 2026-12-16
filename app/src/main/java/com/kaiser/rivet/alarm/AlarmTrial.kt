package com.kaiser.rivet.alarm

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.UserPromptChoice
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Capture synchronously at the Android callback, before opening the DB or queuing a coroutine.
internal data class AlarmArrival(
    val wall: Long = System.currentTimeMillis(),
    val elapsed: Long = SystemClock.elapsedRealtime(),
)

// No model files, account, workspace, real chat history or transport in the phone check.
internal object AlarmTrial {
    private val launch = Mutex()
    private var hiddenAt = 0L
    const val WINDOW_MS = 120_000L
    private const val NOTE = "Report one local wake."
    const val REPLY = "Local test: I received my alarm."
    const val INTERRUPTED = "Inconclusive · local check interrupted. No confirmed reply · 0 API calls · no retry."
    val config = ProviderConfig("rivet-alarm-check", ProviderType.OpenAiCompatible, "Alarm check",
        "https://alarm-check.invalid/v1", "rivet-alarm-check")
    val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "") }

    @Suppress("DEPRECATION")
    fun available(context: Context) = runCatching {
        context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            .metaData?.getBoolean("com.kaiser.rivet.ALARM_TRIAL") == true
    }.getOrDefault(false)

    private fun trace(context: Context) = context.getSharedPreferences("alarm-check", Context.MODE_PRIVATE)

    @Synchronized
    fun visible(context: Context, showing: Boolean) {
        if (!available(context)) return
        val now = System.currentTimeMillis()
        hiddenAt = if (showing) 0L else now
        val state = trace(context)
        if (state.getLong("until", 0L) < now) return
        if (showing) {
            if (state.contains("hidden")) state.edit().putBoolean("returned", true).commit()
        } else if (!state.contains("hidden") || state.getBoolean("returned", false)) {
            state.edit().putLong("hidden", now).remove("returned").commit()
        }
    }

    // Home can arrive while the hidden chat and its ticket are still being created.
    @Synchronized
    private fun begin(context: Context, ticket: AlarmTicket, tappedAt: Long) {
        val armed = AlarmArrival()
        val edit = trace(context).edit().clear().putString("token", ticket.id)
            .putLong("until", ticket.due + WINDOW_MS)
            .putLong("bootWall", armed.wall - armed.elapsed)
        if (hiddenAt >= tappedAt) edit.putLong("hidden", hiddenAt)
        check(edit.commit())
    }

    suspend fun start(context: Context, sessions: CodingSessions, store: AlarmStore): String? = launch.withLock {
        val tappedAt = System.currentTimeMillis()
        if (!available(context)) return "The local check is not available."
        if (store.trial()?.live == true) return "A local alarm check is already running."
        val id = sessions.createAlarmTrial(config)
        val permit = AlarmPermit(id, checkNotNull(source.composerRoutePin(config)), null,
            UserPromptChoice.Defaults.revision(), AutonomyMode.Ask)
        val ticket = AlarmTicket(permit, System.currentTimeMillis() + 60_000L, ZoneId.systemDefault().id,
            NOTE, "", null, null, probe = true)
        withContext(NonCancellable + Dispatchers.IO) {
            var armed = false
            try {
                check(store.enable(permit))
                begin(context, ticket, tappedAt)
                store.arm(ticket).also { armed = it == null }
            } finally {
                if (!armed) sessions.discardAlarmTrial(id)
            }
        }
    }

    // The timer and the job can arrive together. Recheck the durable ticket under the same lock.
    suspend fun deliver(
        context: Context, store: AlarmStore, ticket: AlarmTicket, fromTimer: Boolean,
        arrival: AlarmArrival, run: suspend () -> Boolean,
    ): Boolean = launch.withLock {
        if (store.trial()?.pending != ticket) return false
        if (arrival.wall < ticket.due || System.currentTimeMillis() < ticket.due) return true
        withContext(Dispatchers.IO) {
            val state = trace(context)
            if (state.getString("token", null) == ticket.id) {
                check(state.edit().putLong("callback", arrival.wall)
                    .putLong("callbackElapsed", arrival.elapsed).putBoolean("timer", fromTimer).commit())
            }
        }
        run()
    }

    fun pendingStatus(context: Context, ticket: AlarmTicket): String {
        val state = trace(context)
        val current = state.getString("token", null) == ticket.id
        val callback = if (current) state.getLong("callback", 0L) else 0L
        val now = AlarmArrival()
        val bootWall = state.getLong("bootWall", 0L)
        return when {
            current && !sameClock(now, bootWall) -> "Inconclusive · timing changed during the check."
            now.wall - ticket.due > WINDOW_MS || current && now.elapsed - (ticket.due - bootWall) > WINDOW_MS -> when {
                callback < ticket.due -> "Inconclusive · no recorded callback within 2 minutes of the target."
                callback - ticket.due > WINDOW_MS -> "Inconclusive · callback outside the 2-minute check window."
                else -> "Inconclusive · callback in time, no confirmed reply within 2 minutes."
            }
            callback >= ticket.due -> "Android called Rivet. No saved reply yet."
            else -> "Waiting for Android. Stay out until the alert or 2 minutes past the target."
        }
    }

    // Wall time defines the RTC target. elapsedRealtime includes sleep, but resets on
    // boot. A clock jump or different boot must not turn a late receipt into a pass.
    private fun sameClock(at: AlarmArrival, bootWall: Long) =
        bootWall > 0L && kotlin.math.abs((at.wall - at.elapsed) - bootWall) <= 1_000L

    @Synchronized
    fun result(context: Context, ticket: AlarmTicket, signal: AlarmSignal? = null): String {
        val state = trace(context)
        val started = state.getString("token", null) == ticket.id
        val hidden = state.getLong("hidden", 0L)
        val callback = state.getLong("callback", 0L)
        val completed = AlarmArrival()
        val now = completed.wall
        val callbackElapsed = state.getLong("callbackElapsed", -1L)
        val elapsed = (completed.elapsed - callbackElapsed)
            .takeIf { callbackElapsed >= 0L && it >= 0L }
        val bootWall = state.getLong("bootWall", 0L)
        val targetElapsed = ticket.due - bootWall
        val entryClock = sameClock(AlarmArrival(callback, callbackElapsed), bootWall)
        val replyClock = sameClock(completed, bootWall)
        val wallLate = callback - ticket.due > WINDOW_MS
        val elapsedLate = callbackElapsed - targetElapsed > WINDOW_MS
        val receipt = when {
            !started || callback !in ticket.due..now || elapsed == null ->
                "Inconclusive · timing unavailable"
            !entryClock -> "Inconclusive · timing changed during the check"
            // A callback already late on both clocks stays late even if the user
            // returns or the clock changes during reply work.
            !replyClock && !(wallLate && elapsedLate) -> "Inconclusive · timing changed during the check"
            wallLate || elapsedLate -> "Inconclusive · callback outside the 2-minute check window"
            hidden == 0L -> "Inconclusive · foreground reply"
            state.getBoolean("returned", false) -> "Inconclusive · reopened before completion"
            hidden > ticket.due -> "Inconclusive · left Rivet after the target"
            now - ticket.due > WINDOW_MS || elapsed > WINDOW_MS || completed.elapsed - targetElapsed > WINDOW_MS ->
                "Inconclusive · callback in time, reply outside the 2-minute check window"
            else -> "PASS · offscreen reply before reopening"
        }
        if (started) state.edit().remove("until").apply()
        val source = if (state.getBoolean("timer", false)) "timer" else "job"
        val delivery = if (started && entryClock && callback in ticket.due..now && elapsed != null) {
            val entry = " · Android $source +${(callback - ticket.due) / 1000}s"
            if (replyClock) "$entry · ${elapsed}ms after callback · reply ${(now - ticket.due) / 1000}s late"
            else "$entry · reply timing unavailable"
        } else ""
        val alert = AlarmCheckNotification.blocked(context)?.let { " · $it" }.orEmpty()
        val arm = signal?.let { " · armed=${it.name}" }.orEmpty()
        return "$receipt$delivery$arm · 1 local reply · 0 API calls$alert"
    }

    class Client : ProviderClient {
        private var replied = false
        override suspend fun listModels() = emptyList<ModelInfo>()
        override suspend fun testConnection() = TestResult(false, "Local check")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            check(!replied && request.tools.isEmpty() && request.model == config.model)
            check(request.messages.count { it.provenance == MessageProvenance.Observation && NOTE in it.text } == 1)
            replied = true
            return AgentResponse(text = REPLY)
        }
    }
}

package com.kaiser.rivet.alarm

import android.content.Context
import android.content.pm.PackageManager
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

// No model files, account, workspace, real chat history or transport in the phone check.
internal object AlarmTrial {
    private val launch = Mutex()
    private const val NOTE = "Report one local wake."
    const val REPLY = "Local test: I received my alarm."
    val config = ProviderConfig("rivet-alarm-check", ProviderType.OpenAiCompatible, "Alarm check",
        "https://alarm-check.invalid/v1", "rivet-alarm-check")
    val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "") }

    @Suppress("DEPRECATION")
    fun available(context: Context) = runCatching {
        context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            .metaData?.getBoolean("com.kaiser.rivet.ALARM_TRIAL") == true
    }.getOrDefault(false)

    private fun trace(context: Context) = context.getSharedPreferences("alarm-check", Context.MODE_PRIVATE)

    fun visible(context: Context, showing: Boolean) {
        if (!available(context)) return
        val state = trace(context)
        if (!state.contains("token")) return
        if (!showing && !state.contains("hidden")) {
            state.edit().putLong("hidden", System.currentTimeMillis()).commit()
        } else if (showing && state.contains("hidden")) state.edit().putBoolean("returned", true).commit()
    }

    suspend fun start(context: Context, sessions: CodingSessions, store: AlarmStore): String? = launch.withLock {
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
                check(trace(context).edit().clear().putString("token", ticket.id).commit())
                store.arm(ticket).also { armed = it == null }
            } finally {
                if (!armed) sessions.discardAlarmTrial(id)
            }
        }
    }

    fun result(context: Context, ticket: AlarmTicket): String {
        val state = trace(context)
        val started = state.getString("token", null) == ticket.id
        val hidden = state.getLong("hidden", 0L)
        val now = System.currentTimeMillis()
        val receipt = when {
            !started || now < ticket.due -> "Inconclusive · timing unavailable"
            hidden == 0L -> "Inconclusive · foreground reply"
            state.getBoolean("returned", false) -> "Inconclusive · reopened before completion"
            hidden > ticket.due -> "Inconclusive · left Rivet after the target"
            else -> "PASS · offscreen reply before reopening"
        }
        val delay = ((now - ticket.due) / 1000).coerceAtLeast(0)
        val alert = AlarmCheckNotification.blocked(context)?.let { " · $it" }.orEmpty()
        return "$receipt · ${delay}s late · 1 local reply · 0 API calls$alert"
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

package com.kaiser.rivet.chat

import android.database.sqlite.SQLiteException
import com.kaiser.rivet.alarm.RepeatedAlarmRequest
import com.kaiser.rivet.provider.ProviderError
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class AlarmApprovalDeferred : Exception()

internal data class TurnFailure(val text: String, val details: String)

// Only typed, app-owned fields may reach a durable receipt or the copyable details view.
internal fun turnFailure(error: Throwable, alarm: Boolean): TurnFailure {
    val message = when (error) {
        is ProviderError.Server -> "Provider server error (HTTP ${error.status})."
        is ProviderError.Unauthorized -> "Provider authentication failed. Check the API key."
        is ProviderError.Forbidden -> "The provider rejected access for this key."
        is ProviderError.ProviderMessage -> error.statusCode?.let { "The provider rejected this request (HTTP $it)." }
            ?: error.text()
        is ProviderError.InvalidResponse -> "The provider returned an unreadable response."
        is ProviderError.ModelNotFound -> "The selected model is not available from this provider."
        is ProviderError -> error.text()
        is AlarmApprovalDeferred -> "This alarm paused before a tool that needs your approval. Resume to review it."
        is RepeatedAlarmRequest -> "The model kept trying to schedule an alarm during a wake. That action needs a normal chat."
        is SocketTimeoutException -> "The connection timed out. Check progress before resuming."
        is UnknownHostException -> "The server address could not be resolved. Check your connection."
        is SSLException -> "The secure connection failed. Check your network."
        is SQLiteException -> "Rivet couldn't save the conversation. Check available storage."
        is IOException -> "Reading or writing data failed. Check your connection and storage."
        is IllegalStateException -> "Rivet couldn't verify the turn state. Check progress before resuming."
        else -> "An unexpected error interrupted ${if (alarm) "the alarm" else "this turn"}. Check progress before resuming."
    }
    val kind = error.javaClass.simpleName.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) } ?: "Exception"
    val stage = when {
        error is ProviderError -> "Provider"
        error is SQLiteException -> "Chat storage"
        error is RepeatedAlarmRequest || error is AlarmApprovalDeferred -> "Alarm tools"
        else -> "Turn execution"
    }
    val code = (error as? ProviderError.Server)?.let { " · HTTP ${it.status}" }.orEmpty()
    val origin = if (alarm) "Alarm" else "Chat"
    return TurnFailure(message, "$origin · $stage · $kind$code\n" +
        "Review completed work before continuing. Another provider request may be billed.")
}

package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.kaiser.rivet.R
import com.kaiser.rivet.alarm.AlarmCheckNotification
import com.kaiser.rivet.alarm.AlarmPhase
import com.kaiser.rivet.alarm.AlarmSlot
import com.kaiser.rivet.alarm.AlarmStore
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.alarm.AlarmTrial
import com.kaiser.rivet.alarm.MAX_WAKE_REQUESTS
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.ui.ProtectedControls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AlarmControl(vm: ChatViewModel, state: ChatUiState) {
    val id = state.currentSessionId ?: return
    val store = vm.modelAlarms ?: return
    val context = LocalContext.current
    val hasTrial = remember(context) { AlarmTrial.available(context) }
    val revision by AlarmStore.revision.collectAsState()
    var slot by remember(id) { mutableStateOf<AlarmSlot?>(null) }
    var access by remember(id) { mutableStateOf<Boolean?>(null) }
    var trial by remember { mutableStateOf<AlarmSlot?>(null) }
    var open by remember(id) { mutableStateOf(false) }
    var message by remember(id) { mutableStateOf<String?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    var loaded by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, revision, open, state.modelSelection, state.currentSessionWorkspaceId) {
        try {
            slot = store.read(id)
            access = if (open) slot?.let { vm.alarmAccessCurrent(it.permit) } else null
            if (hasTrial) trial = store.trial()
            loaded = true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "Couldn't read AI alarms." }
    }
    fun act(block: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                message = block()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Couldn't update the alarm. Check the saved status." }
            finally { busy = false }
        }
    }
    IconButton(onClick = { open = true }, enabled = state.ready) {
        Icon(painterResource(R.drawable.ic_ai_alarm), "AI alarm",
            tint = if (slot != null) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
    if (!open) return
    val saved = slot
    val pending = saved?.pending
    val trialRow = trial
    ProtectedControls {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("AI alarm") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (hasTrial) {
                        Text("Local check · no API or model download", style = MaterialTheme.typography.titleSmall)
                        Text("Press Home or swipe away in Recents before the target. This checks an offscreen " +
                            "reply, not whether Android killed the app. Force stop blocks jobs until you reopen.")
                        Text(AlarmCheckNotification.status(context))
                        if (trialRow?.ticket != null) {
                            Text("Target ${trialRow.ticket.timeLabel}")
                            Text(when (trialRow.phase) {
                                AlarmPhase.Pending, AlarmPhase.Claimed -> pendingCheckStatus(trialRow.ticket, trialRow.phase == AlarmPhase.Claimed)
                                else -> trialRow.result
                            })
                        }
                        if (trialRow?.pending != null) {
                            TextButton(onClick = { act {
                                store.cancel(checkNotNull(trialRow.pending))
                                null
                            } }, enabled = !busy) { Text("Cancel local check") }
                        } else {
                            TextButton(onClick = { act { vm.runAlarmTrial() } },
                                enabled = loaded && trialRow?.live != true && !busy) { Text("Test in 1 minute") }
                        }
                    }
                    message?.let { Text(it) }
                    val model = saved?.permit?.route?.modelId ?: state.modelSelection?.modelId
                    val label = when {
                        saved == null -> "Off for this chat"
                        access == false -> "Paused · check model and access, then allow again"
                        access == true -> "On for this chat"
                        else -> "Checking access"
                    }
                    Text(model?.let { "$label · ${displaySafeText(it)}" } ?: label,
                        style = MaterialTheme.typography.titleSmall)
                    saved?.ticket?.let { ticket ->
                        Text("${ticket.timeLabel}\n${displaySafeText(ticket.message)}\n${saved.result}")
                    }
                    pending?.let {
                        TextButton(onClick = { act {
                            if (store.cancel(it)) "Alarm canceled." else "Alarm already started or changed."
                        } }, enabled = !busy) { Text("Cancel alarm") }
                    }
                    Text("Let the model choose a time and note, then resume automatically with Rivet closed. " +
                        "One pending alarm, up to 4 per day in this chat.")
                    Text("Up to $MAX_WAKE_REQUESTS requests per wake. Uses ChatGPT plan allowance or API credit " +
                        "and may use mobile data. Ask still needs approval. YOLO can run project commands " +
                        "and change files without asking. No browser, phone actions or workers.")
                    Text("Never before the target. Android can delay it by an hour or more. Offline, asleep or " +
                        "powered off? It waits for Android and a connection. After Force stop, open Rivet again. " +
                        "Changing model or access can stop it.")
                }
            },
            confirmButton = {
                if (saved != null) {
                    TextButton(onClick = { vm.disableModelAlarm(id); message = null }, enabled = !busy) {
                        Text("Stop and turn off")
                    }
                } else TextButton(onClick = { act {
                    if (vm.enableModelAlarm(id)) "AI alarms enabled." else "Check the cloud model, sign-in and project access in an idle chat."
                } }, enabled = loaded && !busy && !state.streaming) { Text("Allow in this chat") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun pendingCheckStatus(ticket: AlarmTicket, claimed: Boolean): String {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember(ticket, claimed) { mutableStateOf(AlarmTrial.pendingStatus(context, ticket)) }
    LifecycleResumeEffect(ticket, claimed) {
        status = AlarmTrial.pendingStatus(context, ticket)
        val timer = scope.launch {
            delay(ticket.due + AlarmTrial.WINDOW_MS + 1L - System.currentTimeMillis())
            status = AlarmTrial.pendingStatus(context, ticket)
        }
        onPauseOrDispose { timer.cancel() }
    }
    return status
}

package com.kaiser.rivet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kaiser.rivet.ui.provider.UpdatesSection
import com.kaiser.rivet.updates.ReleaseUpdate
import com.kaiser.rivet.updates.UpdateUiState
import com.kaiser.rivet.updates.UpdatesViewModel
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class UpdateReminderSnooze(val version: String, val date: LocalDate)

internal fun dismissedUpdate(version: String, today: LocalDate, checked: Boolean): UpdateReminderSnooze? =
    if (checked) UpdateReminderSnooze(version, today) else null

internal fun launchUpdate(
    state: UpdateUiState,
    snooze: UpdateReminderSnooze?,
    today: LocalDate,
    runActive: Boolean = false,
): ReleaseUpdate? {
    if (runActive) return null
    val release = (state as? UpdateUiState.Available)?.release ?: return null
    return release.takeUnless { snooze == UpdateReminderSnooze(release.version.toString(), today) }
}

@Composable
internal fun LaunchUpdateReminder(
    versionName: String,
    settings: AppearanceStore,
    runActive: Boolean,
    claimCheck: () -> Boolean,
    updates: UpdatesViewModel = viewModel(),
) {
    val state by updates.state.collectAsState()
    var snooze by remember(settings) { mutableStateOf<UpdateReminderSnooze?>(null) }
    var settingsReady by remember(settings) { mutableStateOf(false) }
    var waitingForCheck by rememberSaveable { mutableStateOf(false) }
    var launchVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    var checked by rememberSaveable { mutableStateOf(false) }
    var showDownload by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(updates, settings) {
        if (claimCheck()) {
            dismissed = false
            checked = false
            showDownload = false
            launchVersion = null
            waitingForCheck = true
            updates.check()
        }
        if (waitingForCheck) {
            val result = updates.state.first { it != UpdateUiState.Checking }
            launchVersion = (result as? UpdateUiState.Available)?.release?.version?.toString()
            waitingForCheck = false
        }
        snooze = settings.updateReminderSnooze.first()
        settingsReady = true
    }
    if (showDownload) {
        AlertDialog(
            onDismissRequest = { showDownload = false },
            title = { Text("Rivet update", style = MaterialTheme.typography.titleMedium) },
            text = { UpdatesSection(versionName, updates, showCheckResult = true) },
            confirmButton = { TextButton(onClick = { showDownload = false }) { Text("Close") } },
        )
        return
    }
    if (dismissed || !settingsReady) return
    val release = launchUpdate(state, snooze, LocalDate.now(), runActive) ?: return
    val version = release.version.toString()
    if (version != launchVersion) return
    val dismiss = {
        dismissed = true
        dismissedUpdate(version, LocalDate.now(), checked)?.let { value ->
            scope.launch {
                try {
                    settings.snoozeUpdateReminder(value)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The card can still close if the setting could not be saved.
                }
            }
        }
        Unit
    }
    val buttonShape = RoundedCornerShape(14.dp)
    AlertDialog(
        onDismissRequest = dismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text("Update available", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Rivet v$version is available. You're on v$versionName.",
                    style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = dismiss, shape = buttonShape) { Text("Later") }
                    Button(onClick = {
                        dismissed = true
                        showDownload = true
                        updates.download()
                    }, shape = buttonShape) { Text("Update") }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(checked, role = Role.Checkbox) { checked = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Text("Don't remind me today")
                }
            }
        },
        confirmButton = {},
    )
}

package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.chat.ContextMeterReading

@Composable
internal fun ComposerContextActions(reading: ContextMeterReading?, openState: () -> Unit, openUsage: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = openState) {
            Text("Current state", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (reading != null) {
            Box(Modifier.heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "Show context and usage", onClick = openUsage)
                .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                ConversationContextMeter(reading)
            }
        }
    }
}

@Composable
internal fun CurrentChatStateDialog(snapshot: String?, openUsage: () -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Current state") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Last recorded in this chat. Opening this doesn't check any service.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(snapshot?.let(::displaySafeText) ?: "No state has been recorded for this chat yet.",
                    Modifier.padding(top = 12.dp))
            }
        },
        dismissButton = { TextButton(onClick = openUsage) { Text("Context & usage") } },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

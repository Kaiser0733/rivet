package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kaiser.rivet.R
import com.kaiser.rivet.credential.MockCredentialCard
import com.kaiser.rivet.credential.MockGitHubReply
import com.kaiser.rivet.credential.MockReceipt
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityLead
import com.kaiser.rivet.ui.UtilityFold

@Composable
internal fun CredentialSettings() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val card = remember(lifecycle) { MockCredentialCard() }
    var reply by remember(card) { mutableStateOf(MockGitHubReply.Private) }
    var pending by remember(card) { mutableStateOf<MockCredentialCard.Review?>(null) }
    var receipt by remember(card) { mutableStateOf<MockReceipt?>(null) }

    fun finish(review: MockCredentialCard.Review, useOnce: Boolean) {
        val resumed = lifecycle.currentState == Lifecycle.State.RESUMED
        receipt = card.decide(review, useOnce && resumed) ?: return
        pending = null
    }

    LifecycleResumeEffect(card) {
        onPauseOrDispose { pending?.let { finish(it, false) } }
    }
    DetailScroll {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UtilityLead(R.drawable.ic_profile, "GitHub · offline demo", card.repository) {
                Text("Live credentials are off. Rivet can’t isolate keys from the terminal.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            UtilityFold(R.drawable.ic_info, "How to use", contentStartPadding = 12.dp) {
                Text("Pick a response, then review the simulated check. Choose Use once to see the result.")
                Text("No keys or network requests.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Simulated response", style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
                for (option in MockGitHubReply.entries) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(option == reply, enabled = pending == null, role = Role.RadioButton) {
                                reply = option
                                receipt = null
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RadioButton(selected = option == reply, onClick = null)
                        Text(option.label())
                    }
                }
            }
            RivetOutlinedButton(onClick = {
                if (lifecycle.currentState == Lifecycle.State.RESUMED && pending == null) {
                    receipt = null
                    pending = card.review(reply)
                }
            }) { Text("Review mock check") }
            receipt?.let { result ->
                SelectionContainer {
                    Text("Mock · ${result.description()}", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }
    }
    pending?.let { review ->
        AlertDialog(
            onDismissRequest = { finish(review, false) },
            title = { Text("Use the demo card once?") },
            text = {
                Text("You requested a GitHub metadata check in Settings.\n\n" +
                    "Repository: ${card.repository}\nSimulated recipient: ${card.recipient}\n" +
                    "Mock reply: ${review.reply.label()}\n\nNothing goes to GitHub.")
            },
            confirmButton = { RivetOutlinedButton(onClick = { finish(review, true) }) { Text("Use once") } },
            dismissButton = { TextButton(onClick = { finish(review, false) }) { Text("Not now") } },
        )
    }
}

private fun MockGitHubReply.label() = when (this) {
    MockGitHubReply.Private -> "Private repository"
    MockGitHubReply.Public -> "Public repository"
    MockGitHubReply.Hidden -> "Access denied or hidden"
    MockGitHubReply.Interrupted -> "Connection lost"
}

private fun MockReceipt.description() = when (this) {
    MockReceipt.NotSent -> "Not sent."
    MockReceipt.Confirmed -> "Repository metadata access confirmed for this check."
    MockReceipt.PublicOnly -> "Public metadata is available. This does not prove credential access."
    MockReceipt.NotConfirmed -> "Access not confirmed."
    MockReceipt.Unknown -> "Check outcome unknown. No retry."
}

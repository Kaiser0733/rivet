package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.chat.ContextMeterReading
import com.kaiser.rivet.storage.ChatUsageHistory
import com.kaiser.rivet.storage.TokenCounts
import java.text.NumberFormat

internal data class UsageSection(val title: String, val rows: List<Pair<String, String>>)

internal data class UsageDetails(val sections: List<UsageSection>, val note: String?)

internal fun usageDetails(context: ContextMeterReading?, history: ChatUsageHistory?): UsageDetails {
    val format = NumberFormat.getIntegerInstance()
    val sections = buildList {
        context?.let {
            val rows = buildList {
                add("Estimated tokens in use" to format.format(it.usedTokens))
                if (it.windowKnown) add("Context limit" to format.format(it.contextWindow))
            }
            add(UsageSection("This chat’s context", rows))
        }
        fun addUsage(title: String, counts: TokenCounts) {
            val rows = listOf(
                "Reported input" to counts.input, "Output" to counts.output,
                "Read from cache" to counts.cacheRead, "Written to cache" to counts.cacheWrite,
            ).mapNotNull { (label, count) -> count?.let { label to format.format(it) } }
            if (rows.isNotEmpty()) add(UsageSection(title, rows))
        }
        history?.let {
            addUsage("Last turn", it.lastTurn)
            addUsage("Session totals", it.totals)
        }
    }
    val note = when {
        history == null -> null
        history.earlierUsageMissing && history.providerUsageMissing ->
            "Earlier cache usage wasn’t recorded. Some requests didn’t report usage."
        history.earlierUsageMissing ->
            "Earlier cache usage wasn’t recorded. Totals cover recorded requests only."
        history.providerUsageMissing -> "Some requests didn’t report usage or cache numbers."
        history.totals == TokenCounts() -> "No usage has been recorded yet."
        else -> null
    }
    return UsageDetails(sections, note)
}

@Composable
internal fun ChatUsageDialog(
    details: UsageDetails,
    onOpenState: (() -> Unit)?,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Context & usage", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                details.sections.forEachIndexed { index, section ->
                    if (index != 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(section.title, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() })
                        for ((label, value) in section.rows) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(value, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                details.note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        dismissButton = onOpenState?.let { open ->
            { TextButton(onClick = open) { Text("Current state") } }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.chat.MemoryReviewDecision
import com.kaiser.rivet.chat.ProjectMemoryReviewActions
import com.kaiser.rivet.storage.MemoryReviewStatus
import com.kaiser.rivet.storage.ProjectMemoryReview

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectMemoryReviewCard(
    reviews: List<ProjectMemoryReview>,
    canApply: Boolean,
    decide: (ProjectMemoryReview, MemoryReviewDecision) -> Unit,
) {
    val row = reviews.firstOrNull() ?: return
    var reviewing by remember(row.id) { mutableStateOf(false) }
    val status = when (row.status) {
        MemoryReviewStatus.Waiting -> "Project memory waiting"
        MemoryReviewStatus.Attempting -> "Project memory save not confirmed"
        MemoryReviewStatus.Failed -> "Project memory not saved"
    }
    val changed = row.reason == ProjectMemoryReviewActions.NOTEBOOK_CHANGED
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
            Text(if (reviews.size > 1) "$status · ${reviews.size} notes" else status,
                style = MaterialTheme.typography.labelLarge)
            Text(row.fact, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium)
            row.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { reviewing = true }) { Text("Review") }
                TextButton(onClick = { decide(row, if (changed) MemoryReviewDecision.Refresh
                    else MemoryReviewDecision.Apply) }, enabled = canApply) {
                    Text(if (row.status == MemoryReviewStatus.Waiting) "Apply" else "Retry")
                }
                TextButton(onClick = { decide(row, MemoryReviewDecision.Discard) }, enabled = canApply) { Text("Discard") }
            }
        }
    }
    if (reviewing) AlertDialog(
        onDismissRequest = { reviewing = false },
        title = { Text("Project memory") },
        text = { Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Add to ${row.projectLabel}:")
            Text(row.fact)
            row.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        } },
        confirmButton = { TextButton(onClick = {
            reviewing = false
            decide(row, if (changed) MemoryReviewDecision.Refresh else MemoryReviewDecision.Apply)
        }, enabled = canApply) { Text(if (changed) "Refresh review" else "Apply") } },
        dismissButton = { TextButton(onClick = { reviewing = false }) { Text("Close") } },
    )
}

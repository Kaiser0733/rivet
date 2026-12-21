package com.kaiser.rivet.ui.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.agent.LessonProposal
import com.kaiser.rivet.agent.LessonRecord
import com.kaiser.rivet.agent.LessonStatus
import com.kaiser.rivet.agent.ProjectLessons
import com.kaiser.rivet.chat.LessonsUiState
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityFold
import com.kaiser.rivet.ui.UtilityLead
import com.kaiser.rivet.ui.chat.displaySafeText

@Composable
internal fun LessonsDetail(
    state: LessonsUiState,
    hasProject: Boolean,
    canConsolidate: Boolean,
    onToggle: (Boolean) -> Unit,
    onConsolidate: () -> Unit,
    onApprove: () -> Unit,
    onDiscard: () -> Unit,
) {
    val active = ProjectLessons.active(state.store?.lessons.orEmpty())
    val history = state.store?.lessons.orEmpty().filter { it.status != LessonStatus.Active }
    DetailScroll {
        UtilityLead(
            R.drawable.ic_skills,
            "Project lessons",
            when {
                !hasProject -> "Open a project to view its lessons."
                state.loading -> "Loading"
                !state.enabled -> "Off for this project"
                state.corrupt -> "Saved lessons couldn't be read"
                active.isEmpty() -> "No lessons yet"
                else -> "${active.size} active"
            },
        )
        if (hasProject) {
            Spacer(Modifier.height(16.dp))
            Text(
                "Lessons are short rules learned from finished chats in this project. " +
                    "They are sent as untrusted reference at the start of new chats. Consolidation only runs when you tap it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            RivetOutlinedButton(onClick = { onToggle(!state.enabled) }, enabled = !state.busy && !state.loading) {
                Text(if (state.enabled) "Turn off project lessons" else "Turn on project lessons")
            }
            Spacer(Modifier.height(12.dp))
            if (!state.enabled) {
                Text("Project lessons are off. Turn them on to review or consolidate lessons for this project.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.error?.let {
                    Text(displaySafeText(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                state.message?.let {
                    Text(displaySafeText(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RivetOutlinedButton(onClick = onConsolidate,
                        enabled = canConsolidate && !state.busy && !state.corrupt) {
                        Text(if (state.busy && state.proposal == null) "Consolidating…" else "Consolidate lessons")
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (active.isEmpty()) {
                    if (!state.loading) {
                        Text("No lessons yet. Consolidate finished chats to propose lessons from them.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Text("Active lessons", style = MaterialTheme.typography.titleSmall)
                    active.forEach { lesson -> LessonCard(lesson) }
                }
                if (history.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    UtilityFold(R.drawable.ic_skills, "Lesson history", "${history.size}") {
                        history.forEach { lesson -> LessonCard(lesson, showStatus = true) }
                    }
                }
            }
        }
    }
    state.proposal?.let { proposal ->
        LessonProposalDialog(
            proposal = proposal,
            busy = state.busy,
            onApprove = onApprove,
            onDiscard = onDiscard,
        )
    }
}

@Composable
private fun LessonCard(lesson: LessonRecord, showStatus: Boolean = false) {
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("When ${displaySafeText(lesson.cue)}", style = MaterialTheme.typography.titleSmall)
            Text(displaySafeText(lesson.rule), style = MaterialTheme.typography.bodyMedium)
            Text(
                "Confidence: ${lesson.confidence.level.wire}; ${displaySafeText(lesson.confidence.reason)}" +
                    if (showStatus) " · ${lesson.status.name.lowercase()}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            lesson.evidence.forEach { evidence ->
                Text(
                    "${evidence.sessionId.take(8)}#${evidence.eventId}: \"${displaySafeText(evidence.quote)}\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LessonProposalDialog(
    proposal: LessonProposal,
    busy: Boolean,
    onApprove: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDiscard() },
        title = { Text("Review lessons") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (proposal.adds.isNotEmpty()) {
                    Text("New lessons", style = MaterialTheme.typography.titleSmall)
                    proposal.adds.forEach { record -> ProposalCard("Add", null, record) }
                }
                if (proposal.merges.isNotEmpty()) {
                    Text("Merged lessons", style = MaterialTheme.typography.titleSmall)
                    proposal.merges.forEach { change ->
                        ProposalCard("Merge", change.before, change.after)
                    }
                }
                if (proposal.supersedes.isNotEmpty()) {
                    Text("Superseded lessons", style = MaterialTheme.typography.titleSmall)
                    proposal.supersedes.forEach { change ->
                        ProposalCard("Supersede", change.before, change.replacement)
                    }
                }
                if (proposal.archives.isNotEmpty()) {
                    Text("Archived lessons", style = MaterialTheme.typography.titleSmall)
                    proposal.archives.forEach { change ->
                        Text("Archive: ${displaySafeText(change.before.cue)} — ${displaySafeText(change.reason)}",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onApprove, enabled = !busy) {
                Text(if (busy) "Saving…" else "Save lessons")
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard, enabled = !busy) { Text("Discard") }
        },
    )
}

@Composable
private fun ProposalCard(label: String, before: LessonRecord?, after: LessonRecord) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (before == null) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        } else {
            Text("$label: ${displaySafeText(before.cue)}", style = MaterialTheme.typography.labelLarge)
            Text("Before: ${displaySafeText(before.rule)}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("When ${displaySafeText(after.cue)}", style = MaterialTheme.typography.bodyMedium)
        Text(displaySafeText(after.rule), style = MaterialTheme.typography.bodyMedium)
        Text("Confidence: ${after.confidence.level.wire}; ${displaySafeText(after.confidence.reason)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        after.evidence.forEach { evidence ->
            Text(
                "${evidence.sessionId.take(8)}#${evidence.eventId}: \"${displaySafeText(evidence.quote)}\"",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

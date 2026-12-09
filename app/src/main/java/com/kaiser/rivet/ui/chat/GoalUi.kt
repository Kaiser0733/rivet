package com.kaiser.rivet.ui.chat

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.agent.GoalCreated
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalPause
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.workspace.sameWorkspaceTree
import java.util.Date

internal fun goalForBar(goal: GoalDocument?, projectLoading: Boolean, workspaceId: String?): GoalDocument? =
    goal?.takeIf { !projectLoading && (it.workspaceId == null || sameWorkspaceTree(it.workspaceId, workspaceId)) }

internal enum class GoalBarAction { Pause, Resume, Edit, Clear }

internal fun goalBarActions(state: GoalState?): List<GoalBarAction> = when (state) {
    GoalState.Active -> listOf(GoalBarAction.Edit, GoalBarAction.Clear, GoalBarAction.Pause)
    GoalState.Paused -> listOf(GoalBarAction.Edit, GoalBarAction.Clear, GoalBarAction.Resume)
    GoalState.Done, GoalState.Dropped, null -> emptyList()
}

private val whitespace = Regex("\\s+")
private const val PAUSE_PREVIEW_CHARS = 240

private fun pausePreview(reason: String): String {
    val prefix = reason.take(PAUSE_PREVIEW_CHARS).dropLastWhile(Char::isHighSurrogate)
    val text = whitespace.replace(prefix, " ").trim()
    return if (prefix.length < reason.length) "$text…" else text
}

private val barRadius = 12.dp
private val roundRadius = 16.dp
private val inset = 4.dp
private val outline = 1.dp
private val actionSize = 36.dp
private val barInnerRadius = barRadius - inset - outline
private val roundInnerRadius = roundRadius - inset - outline

private fun goalIcon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(pathData = PathParser().parsePathString(path).toNodes(),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    .build()

private val targetIcon = goalIcon("Goal", "M20,12 A8,8 0,1 1,12 4 M16,12 A4,4 0,1 1,12 8 M12,12 L20,4 M16,4 H20 V8")
private val pauseIcon = goalIcon("Pause", "M9,6 V18 M15,6 V18")
private val resumeIcon = goalIcon("Resume", "M9,5 L19,12 L9,19 Z")
private val clearIcon = goalIcon("Clear", "M4,7 H20 M9,7 V4 H15 V7 M6,7 L7,20 H17 L18,7 M10,10 V16 M14,10 V16")

@Composable
internal fun GoalBar(
    goal: GoalDocument?,
    ready: Boolean,
    attachOffer: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onEdit: (String) -> Unit,
    onClear: () -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = goalBarActions(goal?.state)
    if (goal == null || actions.isEmpty()) return

    val paused = goal.state == GoalState.Paused
    val pause = goal.pause.takeIf { paused }
    val oldNote = if (paused && pause == null) goal.progress.lastOrNull()?.text else null
    val userPaused = pause == GoalPause.User || oldNote == "Paused by user"
    val reason = (pause as? GoalPause.Model)?.reason ?: oldNote?.takeUnless { userPaused || it == "Goal set" }
    val reasonPreview = remember(reason) { reason?.let(::pausePreview) }
    val editKey = goal.editKey()
    var editing by rememberSaveable(editKey) { mutableStateOf(false) }
    var editingObjective by rememberSaveable(editKey) { mutableStateOf(false) }
    var draft by rememberSaveable(editKey) { mutableStateOf(goal.text) }
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(barRadius),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(outline, colors.outlineVariant),
        ) {
            Row(
                Modifier.padding(inset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(inset),
            ) {
                if (editing) {
                    val focus = remember { FocusRequester() }
                    Surface(
                        Modifier.weight(1f).padding(start = 6.dp),
                        shape = RoundedCornerShape(barInnerRadius),
                        color = colors.surfaceContainerHighest,
                    ) {
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            modifier = Modifier.padding(8.dp).focusRequester(focus)
                                .semantics { contentDescription = "Goal objective" },
                            textStyle = MaterialTheme.typography.bodyMedium.merge(TextStyle(color = colors.onSurface)),
                            cursorBrush = SolidColor(colors.primary),
                            maxLines = 3,
                        )
                    }
                    LaunchedEffect(focus) { if (editingObjective) focus.requestFocus() }
                    GoalAction(painterResource(R.drawable.ic_check), "Save goal", ready && draft.isNotBlank()) {
                        val text = draft.trim()
                        if (text == goal.text) editing = false else onEdit(text)
                    }
                    GoalAction(painterResource(R.drawable.ic_close), "Cancel editing", true) {
                        draft = goal.text
                        editing = false
                    }
                } else {
                    Icon(rememberVectorPainter(targetIcon), null,
                        Modifier.padding(start = 6.dp).size(18.dp),
                        tint = if (goal.state == GoalState.Active) colors.primary else colors.onSurfaceVariant)
                    if (reasonPreview != null) {
                        Column(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Show goal details") {
                            draft = goal.text
                            editingObjective = false
                            editing = true
                        }) {
                            Text(if (pause is GoalPause.Model) "Agent paused" else "Paused goal",
                                style = MaterialTheme.typography.labelMedium, color = colors.tertiary)
                            Text(displaySafeText(reasonPreview), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        Text(if (!paused) "Ongoing goal" else if (userPaused) "Paused by you" else "Paused goal",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (!paused) colors.onSurface else colors.onSurfaceVariant)
                        Text(displaySafeText(goal.text), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    for (action in actions) {
                        when (action) {
                            GoalBarAction.Pause -> GoalAction(rememberVectorPainter(pauseIcon), "Pause goal", ready, onPause)
                            GoalBarAction.Resume -> GoalAction(rememberVectorPainter(resumeIcon), "Resume goal", ready, onResume)
                            GoalBarAction.Edit -> GoalAction(painterResource(R.drawable.ic_edit), "Edit goal", ready) {
                                draft = goal.text
                                editingObjective = true
                                editing = true
                            }
                            GoalBarAction.Clear -> GoalAction(rememberVectorPainter(clearIcon), "Clear goal", ready, onClear)
                        }
                    }
                }
            }
        }
        if (editing && reason != null) {
            Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text(if (pause is GoalPause.Model) "Why the agent paused" else "Last progress note",
                    style = MaterialTheme.typography.labelMedium)
                Text(displaySafeText(reason), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (attachOffer && !editing) {
            TextButton(onClick = onAttach, enabled = ready, modifier = Modifier.align(Alignment.End)) {
                Text("Attach to project")
            }
        }
    }
}

@Composable
private fun GoalAction(icon: Painter, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(actionSize).clip(RoundedCornerShape(barInnerRadius))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f))
    }
}

@Composable
internal fun GoalCreatedCard(goal: GoalCreated) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(barRadius),
        color = colors.surfaceContainerLow, border = BorderStroke(outline, colors.outlineVariant),
    ) {
        Column(Modifier.padding(inset), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(rememberVectorPainter(targetIcon), null, Modifier.size(16.dp), tint = colors.primary)
                Text("Goal created", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                Text("Active", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                Text("Rounds: 0/${goal.maxRounds}", style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant)
            }
            Surface(shape = RoundedCornerShape(barInnerRadius), color = colors.surfaceContainer) {
                Text(displaySafeText(goal.objective), Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun GoalRoundRow(round: GoalRoundSource, messageKey: Int) {
    var expanded by rememberSaveable(round, messageKey) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val time = remember(context, round.startedAtMillis) {
        round.startedAtMillis?.let { DateFormat.getTimeFormat(context).format(Date(it)) }
    }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(roundRadius),
        color = colors.surfaceContainer,
        border = BorderStroke(outline, colors.outlineVariant),
    ) {
        Column(Modifier.padding(inset)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(roundInnerRadius))
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide round details" else "Show round details") {
                        expanded = !expanded
                    }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(rememberVectorPainter(targetIcon), null, Modifier.size(17.dp), tint = colors.primary)
                Text("Continuing goal", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                time?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
                Icon(painterResource(if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right),
                    null, Modifier.size(16.dp))
            }
            if (expanded) {
                Surface(shape = RoundedCornerShape(roundInnerRadius),
                    color = colors.surfaceContainerHigh) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                        Text("Round ${round.number}/${round.maxRounds}", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

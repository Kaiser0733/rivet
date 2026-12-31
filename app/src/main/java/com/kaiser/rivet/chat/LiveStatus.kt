package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentToolLifecycle
import com.kaiser.rivet.agent.AgentToolLifecycleStage
import com.kaiser.rivet.provider.isRateWaitLabel

// Wording and seconds formatting for the live turn status. Kept free of Compose and
// Android types so the rules can be checked without building the UI.

internal val activeToolStages = setOf(
    AgentToolLifecycleStage.Queued,
    AgentToolLifecycleStage.AwaitingApproval,
    AgentToolLifecycleStage.Started,
)

internal val terminalToolStages = setOf(
    AgentToolLifecycleStage.Completed,
    AgentToolLifecycleStage.Failed,
    AgentToolLifecycleStage.Denied,
    AgentToolLifecycleStage.Blocked,
    AgentToolLifecycleStage.Cancelled,
)

/** Latest event per call, so an older duplicate can never revive a finished tool. */
internal fun activeToolOperations(events: List<AgentToolLifecycle>): List<AgentToolLifecycle> {
    val latest = linkedMapOf<String, AgentToolLifecycle>()
    for (event in events) latest[event.correlationKey] = event
    return latest.values.filter { it.stage in activeToolStages }
}

internal fun mergeToolLifecycle(
    events: List<AgentToolLifecycle>,
    event: AgentToolLifecycle,
    maxEvents: Int,
): List<AgentToolLifecycle> {
    val existing = events.lastOrNull { it.correlationKey == event.correlationKey }
    if (existing != null && existing.stage in terminalToolStages && event.stage !in terminalToolStages) return events
    if (existing == event) return events
    return (events.filterNot { it.correlationKey == event.correlationKey } + event).takeLast(maxEvents)
}

internal fun liveStatusLabel(activity: String?, toolRunning: Boolean,
                             writing: Boolean, waitingForApproval: Boolean): String = when {
    waitingForApproval -> "Waiting for approval"
    activity == "Stopping…" -> "Stopping"
    // A provider wait has its own countdown; it must never read as a stalled thought.
    isRateWaitLabel(activity) -> activity!!
    // While a tool runs the activity text already names what it is doing.
    toolRunning -> activity?.trim()?.trimEnd('…', '.')?.trim()?.ifBlank { null } ?: "Working"
    writing -> "Writing"
    // Nothing has arrived yet: the model is reading the turn and its context.
    else -> "Thinking"
}

internal fun liveStatusLine(label: String, elapsedSeconds: Long): String {
    val seconds = if (elapsedSeconds < 0) 0 else elapsedSeconds
    val clock = if (seconds < 60) "${seconds}s"
        else "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
    return "$label · $clock"
}

// A command holds the project lock until it exits, so Undo and retry cannot finish
// while one runs. Saying so is better than accepting a tap that does nothing.
internal fun commandBusyReason(commandRunning: Boolean): String? =
    if (commandRunning) "A command is running. Undo and retry work again when it finishes."
    else null

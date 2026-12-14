package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserDriving
import com.kaiser.rivet.browser.BrowserEvalPolicy
import com.kaiser.rivet.browser.BrowserUiState
import com.kaiser.rivet.runtime.ManagedProcessInfo
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A local observation, not a poll of remote services or a grant of access. */
internal object RuntimeSnapshot {
    const val KIND = "runtime_snapshot"
    const val INTRO = "Current Rivet state"
    const val REPLACES = "supersedes older notes"
    private const val UNKNOWN = "Remote run/version, queue age, GPU, start/step/ETA, cancellations, " +
        "account, quota, score, checkpoint/artifact: unknown. Verify; never restart from notes."

    data class Facts(
        val project: String?,
        val grants: List<String>,
        val autonomy: AutonomyMode,
        val subagents: Boolean,
        val explicitGrantsOnly: Boolean = false,
        val browserOrigin: String? = null,
        val jobs: List<String> = emptyList(),
        val diagnostics: String = "",
    )

    private fun label(value: String) =
        InternalContext.clampUtf8(AgentContext.redact(value).map {
            if (it.isISOControl() || it == '"' || it == '\u2028' || it == '\u2029') ' ' else it
        }.joinToString(""), 64, "…")

    private fun body(facts: Facts): String = buildString {
        append("Current project: ").append(facts.project?.let { "\"${label(it)}\"" } ?: "none").append(".\n")
        val grants = facts.grants.joinToString(", ") { label(it) }
        if (grants.isNotEmpty() && (facts.explicitGrantsOnly || grants.toByteArray().size > 96)) {
            append("External: list grants")
        } else {
            append("Granted folders: ").append(grants.ifEmpty { "none" })
        }
        append(".\n")
        append(approval(facts.autonomy)).append('\n')
        append(filePolicy(facts.project != null)).append('\n')
        append(if (facts.subagents) "Subagents are available in this chat." else "No subagents in this chat.")
        append("\nBrowser origin: ").append(facts.browserOrigin ?: "unknown").append(". ")
        append(UNKNOWN)
        append("\nJobs: ").append(facts.jobs.joinToString("; ").ifEmpty { "none verified" })
        if (facts.diagnostics.isNotBlank()) append('\n').append(facts.diagnostics)
    }

    fun render(facts: Facts, at: Instant): String =
        "$INTRO as of ${at.truncatedTo(ChronoUnit.SECONDS)} (app; $REPLACES; not permission).\n${body(facts)}"

    fun updates(messages: List<AgentMessage>, workspace: String?, facts: Facts): List<AgentMessage> {
        val previous = messages.asReversed().firstNotNullOfOrNull { message ->
            if (message.internalContext?.kind != KIND) null else message.validatedContext()?.takeIf { it.workspaceId == workspace }
        }
        val current = body(facts)
        if (previous != null && previous.content.startsWith(INTRO) && previous.content.substringAfter('\n') == current) {
            return emptyList()
        }
        val text = render(facts, Instant.ofEpochMilli(TimeContext.observedAt(messages, workspace)))
        return listOf(InternalContext(kind = KIND, workspaceId = workspace, content = text,
            digest = InternalContext.digest(text)).event())
    }

    // Require an admitted receipt and a live owner match. Never infer a job from prose
    // or expose process labels, browser paths, titles or account names.
    fun live(facts: Facts, currentTurn: List<AgentMessage>, active: List<ManagedProcessInfo>,
             browser: BrowserUiState?, session: String?): Facts {
        if (session == null || currentTurn.isEmpty()) return facts
        val results = currentTurn.indices.reversed().asSequence()
            .filter { currentTurn[it].role == AgentRole.Assistant && currentTurn[it].toolCalls.isNotEmpty() }
            .flatMap { currentTurn.receiptsForCallsAt(it).values.toList().asReversed().asSequence() }
        fun AgentToolResult.field(key: String): String? = if (error || content.length > 65536) null else
            runCatching { Json.parseToJsonElement(content).jsonObject[key]?.jsonPrimitive?.content }.getOrNull()
        val origin = browser?.takeIf { state ->
            state.agentRunActive && state.watchSessionId == session && state.pageReady && !state.teardownRequested &&
                state.driving == BrowserDriving.Agent && state.error == null && state.chatPage?.url == state.url &&
                results.firstOrNull { it.name.startsWith("browser_") }?.field("url") == state.url
        }?.let { BrowserEvalPolicy.originOf(it.url)?.takeIf { origin -> origin.length <= 96 } }
        val owned = if (active.isEmpty()) emptySet() else results.filter {
            it.name == "spawn_process" || it.name == "run_command" || it.name == "start_preview"
        }.mapNotNull { it.field("process_id") }.toSet()
        val jobs = active.filter { it.id in owned }.sortedBy { it.id }.take(2).map {
            val start = Instant.ofEpochMilli(it.startedAtMillis).truncatedTo(ChronoUnit.SECONDS)
            "${it.kind} ${it.status} since $start"
        }
        return facts.copy(browserOrigin = origin, jobs = jobs)
    }

    private fun approval(mode: AutonomyMode): String = when (mode) {
        AutonomyMode.Ask -> "Approval prompts are on (sensitive actions)."
        AutonomyMode.BasicYolo -> "Basic YOLO: sensitive actions still ask."
        AutonomyMode.Yolo -> "Full YOLO is on. No approval prompts."
    }

    private fun filePolicy(bound: Boolean): String = if (bound) {
        "Grants, HOME and TMPDIR: outside the workspace and outside Undo."
    } else {
        "No project is bound; grants and phone tools are outside Undo."
    }
}

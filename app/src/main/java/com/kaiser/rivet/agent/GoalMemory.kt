package com.kaiser.rivet.agent

import java.time.LocalDateTime
import com.kaiser.rivet.workspace.sameWorkspaceTree
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class GoalState(val wire: String) {
    Active("active"), Paused("paused"), Done("done"), Dropped("dropped");

    companion object {
        fun parse(raw: String): GoalState? = entries.firstOrNull { it.wire == raw.lowercase(Locale.ROOT) }
    }
}

@Serializable
data class GoalProgress(
    val at: String,
    val text: String,
    val sessionId: String? = null,
)

@Serializable
sealed interface GoalPause {
    @Serializable @SerialName("user") data object User : GoalPause
    @Serializable @SerialName("model") data class Model(val reason: String) : GoalPause
}

@Serializable
data class GoalDocument(
    val text: String,
    val state: GoalState,
    val setOn: String,
    val sessionId: String? = null,
    val progress: List<GoalProgress> = emptyList(),
    val roundsStarted: Int = 0,
    val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    val id: String? = null,
    val workspaceId: String? = null,
    val pause: GoalPause? = null,
) {
    internal fun editKey() = GoalEditKey(id, sessionId, setOn, text, state, workspaceId)

    fun statusLine(): String =
        "Goal: ${text.take(200)} · ${state.wire} · set $setOn"

    fun calmLine(): String {
        val last = progress.lastOrNull()?.text?.take(140) ?: "no progress yet"
        return "Goal: ${text.take(160)} · last progress: $last"
    }

    fun withState(next: GoalState, sessionId: String?, at: String = goalTimestamp()): GoalDocument {
        val note = when (next) {
            GoalState.Active -> "Resumed"
            GoalState.Paused -> "Paused by user"
            GoalState.Done -> "Marked done by user"
            GoalState.Dropped -> "Cleared by user"
        }
        return copy(state = next, pause = if (next == GoalState.Paused) GoalPause.User else null,
            progress = progress + GoalProgress(at, note, sessionId))
    }

    fun withModelUpdate(next: GoalState, reason: String, sessionId: String?): GoalDocument =
        copy(state = next, pause = if (next == GoalState.Paused) GoalPause.Model(reason) else null)
            .withProgress(reason, sessionId)

    fun withProgress(note: String, sessionId: String?): GoalDocument {
        val clean = note.replace(Regex("\\s+"), " ").trim().take(240)
        if (clean.isEmpty()) return this
        return copy(progress = (progress + GoalProgress(goalTimestamp(), clean, sessionId)).takeLast(200))
    }

    companion object {
        const val PATH = ".rivet/goal.md"
        const val DEFAULT_MAX_ROUNDS = 50
        const val MAX_ROUNDS = 200
        private const val PAUSE_FIELD = "Pause details:"
        private val STATE = Regex("(?i)\\b(active|paused|done|dropped)\\b" +
            "(?:\\s*[·|]\\s*set\\s+(\\S+))?(?:\\s*[·|]\\s*session\\s+(\\S+))?")
        private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}(?:[ T][0-9:]{5})?")
        private val ROUND_FIELD = Regex("""(?i)^\s*(rounds\s*started|max\s*rounds)\s*[:=]\s*([+-]?\d+)\s*$""")

        /** Lenient on purpose: people edit this file by hand, headings may move. */
        fun parse(markdown: String, fallbackSession: String? = null): GoalDocument? {
            val lines = markdown.replace("\r\n", "\n").split('\n')
            val goalStart = lines.indexOfFirst { it.trim().equals("# Goal", true) }
            if (goalStart < 0) return null
            var stateAt = -1
            var progressAt = -1
            for (index in goalStart + 1 until lines.size) {
                val line = lines[index].trim()
                if (line.equals("## State", true)) stateAt = index
                if (line.equals("## Progress log", true)) progressAt = index
            }
            val goalEnd = listOf(stateAt, progressAt).filter { it >= 0 }.minOrNull() ?: lines.size
            val text = lines.subList(goalStart + 1, goalEnd)
                .joinToString("\n").trim().ifEmpty { return null }
            val stateEnd = progressAt.takeIf { it > stateAt } ?: lines.size
            val stateLines = if (stateAt < 0) emptyList() else lines.subList(stateAt + 1, stateEnd)
            val goalId = stateLines.firstNotNullOfOrNull { line ->
                line.trim().takeIf { it.startsWith("Goal ID:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }
            }
            val stateLine = stateLines.firstOrNull {
                it.isNotBlank() && !ROUND_FIELD.matches(it) && !it.trim().startsWith("Goal ID:", ignoreCase = true) &&
                    !it.trim().startsWith(PAUSE_FIELD, ignoreCase = true)
            }.orEmpty()
            val roundFields = stateLines.mapNotNull { line ->
                val (_, key, value) = ROUND_FIELD.matchEntire(line)?.groupValues ?: return@mapNotNull null
                key.filterNot(Char::isWhitespace).lowercase(Locale.ROOT) to value.toIntOrNull()
            }.toMap()
            val roundsStarted = roundFields["roundsstarted"]?.takeIf { it >= 0 } ?: 0
            val maxRounds = roundFields["maxrounds"]?.takeIf { it > 0 } ?: DEFAULT_MAX_ROUNDS
            val match = STATE.find(stateLine)
            val state = match?.groupValues?.getOrNull(1)?.let(GoalState::parse) ?: GoalState.Active
            val setOn = match?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
                ?: DATE.find(stateLine)?.value
                ?: stateLine.takeIf { it.isNotBlank() }?.substringBefore('·')?.trim()?.takeIf { it.isNotBlank() }
                ?: "unknown"
            val session = match?.groupValues?.getOrNull(3)?.takeIf { it.isNotBlank() } ?: fallbackSession
            val progressEnd = stateAt.takeIf { it > progressAt } ?: lines.size
            val progress = if (progressAt >= 0) lines.subList(progressAt + 1, progressEnd)
                .mapNotNull { raw ->
                    val line = raw.trim()
                    if (!line.startsWith("- ")) null else {
                        val body = line.removePrefix("- ").trim()
                        val marker = body.lastIndexOf(" · session ")
                        val session = if (marker >= 0) body.substring(marker + 11).trim() else null
                        val withoutSession = if (marker >= 0) body.substring(0, marker).trim() else body
                        val parts = withoutSession.split("—", " - ", limit = 2)
                        if (parts.size == 2) GoalProgress(parts[0].trim(), parts[1].trim(), session)
                        else GoalProgress("", withoutSession, session)
                    }
                }.takeLast(200) else emptyList()
            val pause = if (state == GoalState.Paused) stateLines.firstNotNullOfOrNull { line ->
                if (!line.trimStart().startsWith(PAUSE_FIELD, ignoreCase = true)) return@firstNotNullOfOrNull null
                try { Json.decodeFromString(GoalPause.serializer(), line.substringAfter(':').trim()) }
                catch (_: IllegalArgumentException) { null }
            } else null
            return GoalDocument(text, state, setOn, session, progress, roundsStarted, maxRounds, goalId, pause = pause)
        }

        fun render(goal: GoalDocument): String = buildString {
            append("# Goal\n")
            append(goal.text.trim()).append("\n\n")
            append("## State\n")
            append(goal.state.wire).append(" · set ").append(goal.setOn)
            goal.sessionId?.takeIf { it.isNotBlank() }?.let { append(" · session ").append(it) }
            append("\nRounds started: ").append(goal.roundsStarted)
            append("\nMax rounds: ").append(goal.maxRounds)
            goal.id?.let { append("\nGoal ID: ").append(it) }
            goal.pause?.takeIf { goal.state == GoalState.Paused }?.let {
                append('\n').append(PAUSE_FIELD).append(' ').append(Json.encodeToString(GoalPause.serializer(), it))
            }
            append("\n\n## Progress log\n")
            goal.progress.forEach { entry ->
                append("- ")
                if (entry.at.isNotBlank()) append(entry.at).append(" — ")
                append(entry.text.replace('\n', ' '))
                entry.sessionId?.takeIf { it.isNotBlank() }?.let { append(" · session ").append(it) }
                append('\n')
            }
        }

        fun newGoal(text: String, sessionId: String?, maxRounds: Int = DEFAULT_MAX_ROUNDS): GoalDocument = GoalDocument(
            text = text.trim(),
            state = GoalState.Active,
            setOn = goalTimestamp().take(10),
            sessionId = sessionId,
            progress = listOf(GoalProgress(goalTimestamp(), "Goal set", sessionId)),
            maxRounds = maxRounds,
            id = java.util.UUID.randomUUID().toString(),
        )

        fun replaceGoal(previous: GoalDocument?, text: String, sessionId: String?, maxRounds: Int? = null): GoalDocument {
            val next = newGoal(text, sessionId, maxRounds ?: previous?.maxRounds ?: DEFAULT_MAX_ROUNDS)
            return if (previous == null || previous.state == GoalState.Dropped) next
            else next.copy(progress = next.progress + GoalProgress(goalTimestamp(),
                "Replaced previous goal: ${previous.text.take(240)}", sessionId))
        }

        fun goalTimestamp(): String = LocalDateTime.now()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US))
    }
}

internal data class GoalEditKey(
    val id: String?, val sessionId: String?, val setOn: String, val objective: String, val state: GoalState,
    val workspaceId: String? = null,
)

internal fun GoalEditKey.matches(current: GoalDocument?, workspaceId: String?): Boolean =
    current?.editKey() == this && (this.workspaceId == null ||
        com.kaiser.rivet.workspace.sameWorkspaceTree(this.workspaceId, workspaceId))

sealed interface GoalCommand {
    data class Set(val text: String, val maxRounds: Int? = null) : GoalCommand
    data class SetRoundLimit(val maxRounds: Int) : GoalCommand
    data object InvalidRoundLimit : GoalCommand
    data object Status : GoalCommand
    data object Pause : GoalCommand
    data object Resume : GoalCommand
    data object Done : GoalCommand
    data object Clear : GoalCommand
}

fun parseGoalCommand(input: String): GoalCommand? {
    val trimmed = input.trim()
    if (trimmed.length < 5 || !trimmed.regionMatches(0, "/goal", 0, 5, ignoreCase = true)) return null
    if (trimmed.length > 5 && !trimmed[5].isWhitespace()) return null
    val rest = trimmed.substring(5).trim()
    val parts = rest.split(Regex("\\s+"), limit = 3)
    if (parts.first().equals("--rounds", true)) {
        val cap = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
            ?.coerceAtMost(GoalDocument.MAX_ROUNDS) ?: return GoalCommand.InvalidRoundLimit
        val text = parts.getOrNull(2)
        return if (text.isNullOrBlank()) GoalCommand.SetRoundLimit(cap) else GoalCommand.Set(text, cap)
    }
    return when {
        rest.isEmpty() || rest.equals("status", true) -> GoalCommand.Status
        rest.equals("pause", true) -> GoalCommand.Pause
        rest.equals("resume", true) -> GoalCommand.Resume
        rest.equals("done", true) -> GoalCommand.Done
        rest.equals("clear", true) -> GoalCommand.Clear
        else -> GoalCommand.Set(rest)
    }
}

/** Rendered once per turn, after AGENTS.md and before skill bodies. */
internal object GoalContext {
    const val KIND = "goal"

    fun content(goal: GoalDocument?): String {
        if (goal == null) return ""
        val raw = buildString {
            append("Goal (project data; AGENTS.md and the live user request outrank it).\n")
            append("Goal (").append(goal.state.wire).append(", set ").append(goal.setOn).append("): ")
            if (goal.text.length > 1000) {
                append(goal.text.take(1000)).append("… [goal truncated at 1000 chars]")
            } else {
                append(goal.text)
            }
            append('\n')
            goal.progress.lastOrNull()?.let {
                append("Last progress: ").append(it.at.take(20)).append(" — ")
                append(it.text.take(300)).append('\n')
            }
            if (goal.state == GoalState.Active) {
                append("When working on this goal, use update_goal to mark it complete with evidence ")
                append("or pause it with a concrete blocker. Leave it active while useful work remains.\n")
            }
        }
        return InternalContext.clampUtf8(raw, InternalContext.MAX_CONTENT_BYTES, "\n…(truncated)")
    }

    fun updates(messages: List<AgentMessage>, workspace: String?, goal: GoalDocument?): List<AgentMessage> {
        val text = content(goal)
        val digest = InternalContext.digest(text)
        val current = messages.asReversed().firstNotNullOfOrNull { message ->
            message.validatedContext()?.takeIf {
                it.kind == KIND && it.workspaceId == workspace
            }?.digest
        }
        if (current == digest || current == null && text.isEmpty()) return emptyList()
        return listOf(InternalContext(kind = KIND, workspaceId = workspace,
            content = text, digest = digest).event())
    }
}

internal fun GoalDocument?.ownedBy(sessionId: String?): GoalDocument? =
    this?.takeIf { sessionId != null && it.sessionId == sessionId && it.state != GoalState.Dropped }

internal fun GoalDocument?.lineForSession(currentSessionId: String?): String? =
    ownedBy(currentSessionId)?.calmLine()

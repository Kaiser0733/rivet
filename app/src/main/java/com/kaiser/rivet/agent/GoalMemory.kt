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

/** Durable project memory is a flat Markdown notebook, one fact per bullet. */
object MemoryFormat {
    const val HEADER = "# Project memory"
    const val SOFT_LINES = 200
    const val PATH = ".rivet/memory.md"
    const val MAX_FACT_CHARS = 500

    private val SECRETS = listOf(
        Regex("(?i)-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----"),
        Regex("\\b(?:sk|rk|pk)-(?:live|test|proj)?[-_A-Za-z0-9]{16,}\\b"),
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}\\b"),
        Regex("\\bxox[baprs]-[A-Za-z0-9-]{10,}\\b"),
        Regex("\\bAKIA[0-9A-Z]{16}\\b"),
        Regex("(?i)\\b(?:api[_-]?key|secret|password|passwd|token)\\s*[:=]\\s*\\S{8,}"),
        Regex("(?i)\\bauthorization\\s*:\\s*bearer\\s+\\S{12,}"),
        Regex("\\bAIza[0-9A-Za-z_-]{20,}\\b"),
    )

    fun hasSecret(text: String): Boolean = SECRETS.any { it.containsMatchIn(text) }

    fun facts(markdown: String): List<String> = markdown.replace("\r\n", "\n").split('\n')
        .mapNotNull { raw ->
            val line = raw.trim()
            if (line.startsWith("- ")) line.removePrefix("- ").trim().takeIf { it.isNotEmpty() } else null
        }

    fun lineCount(markdown: String): Int = facts(markdown).size

    /** Exact line diff for the approval dialog; bounded so a huge notebook stays readable. */
    fun diff(before: String, after: String, maxChars: Int = 2_000): String {
        if (before == after) return "(no change)"
        val old = if (before.isEmpty()) emptyList()
            else before.replace("\r\n", "\n").split('\n')
        val new = if (after.isEmpty()) emptyList()
            else after.replace("\r\n", "\n").split('\n')
        var prefix = 0
        while (prefix < old.size && prefix < new.size && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < old.size - prefix && suffix < new.size - prefix &&
            old[old.lastIndex - suffix] == new[new.lastIndex - suffix]) suffix++
        val removed = old.subList(prefix, old.size - suffix)
        val added = new.subList(prefix, new.size - suffix)
        val text = buildString {
            removed.forEach { append("- ").append(it).append('\n') }
            added.forEach { append("+ ").append(it).append('\n') }
        }
        return if (text.length <= maxChars) text else text.take(maxChars) + "\n… diff truncated"
    }

    fun needsGardening(markdown: String): Boolean = lineCount(markdown) >= SOFT_LINES

    fun render(facts: List<String>): String = buildString {
        append(HEADER).append("\n\n")
        facts.forEach { append("- ").append(it.replace('\n', ' ')).append('\n') }
    }

    sealed interface Append {
        data class Saved(val markdown: String, val lines: Int, val garden: Boolean) : Append
        data class Refused(val code: String) : Append
    }

    fun append(markdown: String, fact: String): Append = append(markdown, listOf(fact))

    fun append(markdown: String, proposals: List<String>): Append {
        val clean = proposals.map { it.replace(Regex("\\s+"), " ").trim() }
        if (clean.isEmpty() || clean.any(String::isEmpty)) return Append.Refused("empty")
        if (clean.any { it.length > MAX_FACT_CHARS }) return Append.Refused("too_long")
        if (clean.any(::hasSecret)) return Append.Refused("secret")
        val current = facts(markdown)
        return saveFacts(current + clean)
    }

    fun replaceAll(markdown: String, edited: String): Append {
        val facts = facts(edited)
        if (hasSecret(edited)) return Append.Refused("secret")
        return saveFacts(facts)
    }

    private fun saveFacts(facts: List<String>): Append.Saved {
        // Consolidate equivalent lines while retaining all distinct user-owned facts.
        val compacted = if (facts.size >= SOFT_LINES) facts.distinctBy {
            it.replace(Regex("""\s+"""), " ").trim()
        } else facts
        return Append.Saved(render(compacted), compacted.size, facts.size >= SOFT_LINES)
    }

    fun forget(markdown: String, index: Int): String {
        val current = facts(markdown)
        if (index !in current.indices) return markdown
        return render(current.filterIndexed { i, _ -> i != index })
    }
}

/** Rendered once per turn, after AGENTS.md and before skill bodies. */
internal object GoalMemoryContext {
    const val KIND = "goal_memory"

    fun content(goal: GoalDocument?, memory: String): String {
        val facts = MemoryFormat.facts(memory)
        if (goal == null && facts.isEmpty()) return ""
        val raw = buildString {
            append("Goal and project memory (project data; AGENTS.md and the live user request outrank memory).\n")
            if (goal != null) {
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
            if (facts.isNotEmpty()) {
                append("Project memory (durable facts; correct stale lines instead of repeating them):\n")
                val shown = facts.takeLast(200)
                if (facts.size > shown.size) {
                    append("(").append(facts.size - shown.size).append(" older facts are not shown here.)\n")
                }
                shown.asReversed().forEach { fact ->
                    append("- ")
                    if (fact.length <= MemoryFormat.MAX_FACT_CHARS) {
                        append(fact)
                    } else {
                        append(fact.take(MemoryFormat.MAX_FACT_CHARS))
                            .append("… [fact truncated at ").append(MemoryFormat.MAX_FACT_CHARS).append(" chars]")
                    }
                    append('\n')
                }
                if (facts.size >= MemoryFormat.SOFT_LINES) {
                    append("Memory is above ").append(MemoryFormat.SOFT_LINES)
                        .append(" lines. Garden it soon: merge related facts and cut stale lines.\n")
                }
            }
        }
        return InternalContext.clampUtf8(raw, InternalContext.MAX_CONTENT_BYTES, "\n…(truncated)")
    }

    fun updates(messages: List<AgentMessage>, workspace: String?, goal: GoalDocument?,
                memory: String): List<AgentMessage> {
        // A fact copied verbatim from current project guidance need not be paid for
        // twice. Never edit the backing notebook: removing that guidance restores the
        // fact on the next observation. Do not collapse merely similar user text.
        val guidance = if (workspace == null || memory.isBlank()) emptySet() else
            ProjectContext.current(messages, workspace).values.asSequence()
                .filterNot { it.removed }.flatMap { it.content.lineSequence() }
                .map { it.trim().removePrefix("- ").trim() }.filter { it.isNotEmpty() }.toSet()
        val facts = if (guidance.isEmpty()) memory else
            MemoryFormat.render(MemoryFormat.facts(memory).filterNot { it in guidance })
        val text = content(goal, facts)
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

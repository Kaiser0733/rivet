package com.kaiser.rivet.agent

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class TaskCheckpoint(
    @SerialName("GOAL") val goal: String = "",
    @SerialName("DECISIONS + WHY") val decisions: List<String> = emptyList(),
    @SerialName("CONSTRAINTS & PREFERENCES") val constraints: List<String> = emptyList(),
    @SerialName("STATE") val state: List<String> = emptyList(),
    @SerialName("OPEN THREADS") val openThreads: List<String> = emptyList(),
    @SerialName("EXACT VALUES") val exactValues: List<String> = emptyList(),
    @SerialName("USER QUOTES") val userQuotes: List<String> = emptyList(),
    @SerialName("ARCHIVE INDEX") val archiveIndex: List<String> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("OMITTED") val omitted: Boolean = false,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("OMITTED SECTIONS") val omittedSections: List<String> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("CURRENT SNAPSHOT") val snapshot: Boolean = false,
) {
    fun merge(update: TaskCheckpoint, pinnedGoal: String): TaskCheckpoint {
        val threads = safeItems(update.openThreads)
        val resolved = threads.filter { it.startsWith(RESOLVED) }
            .map { it.removePrefix(RESOLVED) }.toSet()
        val archive = (safeItems(update.archiveIndex).map { it.take(120) } + archiveIndex).distinct()
        return TaskCheckpoint(
            goal = pinnedGoal,
            decisions = mergeItems(if (update.snapshot) emptyList() else decisions, update.decisions)
                .distinctBy { it.trim().removeSuffix(".") },
            constraints = mergeItems(constraints, update.constraints),
            state = mergeItems(if (update.snapshot) emptyList() else state, update.state),
            openThreads = (openThreads.filterNot { update.snapshot || it in resolved || it.startsWith(RESOLVED) } +
                threads.filterNot { it.startsWith(RESOLVED) }).distinct(),
            exactValues = mergeItems(if (update.snapshot) emptyList() else exactValues, update.exactValues),
            userQuotes = userQuotes,
            archiveIndex = archive.take(8),
            omitted = omitted || archive.size > 8,
            omittedSections = (omittedSections +
                if (archive.size > 8) listOf("ARCHIVE INDEX") else emptyList()).distinct(),
        )
    }

    fun withUserAnchors(removed: List<AgentMessage>): TaskCheckpoint {
        val lines = removed.asReversed().asSequence().filter { it.role == AgentRole.User }
            .flatMap { message ->
                if (message.text.toByteArray(Charsets.UTF_8).size <= 320) sequenceOf(message.text)
                else message.text.lineSequence()
            }
            .filter { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= 320 && AgentContext.redact(it) == it }
        val candidates = (lines + userQuotes.asSequence()).distinct().toList()
        val pinned = candidates.filter { line ->
            !line.trimEnd().endsWith('?') && pinnedQuote.containsMatchIn(line)
        }
        // Casual requests and expired deadlines are searchable in the original chat.
        return copy(userQuotes = pinned.take(16), omitted = omitted || pinned.size > 16,
            omittedSections = (omittedSections +
                if (pinned.size > 16) listOf("USER QUOTES") else emptyList()).distinct())
    }

    fun fit(maxBytes: Int): TaskCheckpoint? {
        if (encode().toByteArray(Charsets.UTF_8).size <= maxBytes) return this
        val withoutState = copy(state = emptyList(), omitted = true,
            omittedSections = (omittedSections + if (state.isNotEmpty()) listOf("STATE") else emptyList()).distinct())
        if (withoutState.encode().toByteArray(Charsets.UTF_8).size > maxBytes) {
            var candidate = withoutState
            while (candidate.encode().toByteArray(Charsets.UTF_8).size > maxBytes) {
                candidate = when {
                    candidate.archiveIndex.isNotEmpty() -> candidate.copy(
                        archiveIndex = candidate.archiveIndex.dropLast(1),
                        omittedSections = (candidate.omittedSections + "ARCHIVE INDEX").distinct())
                    candidate.userQuotes.isNotEmpty() -> candidate.copy(
                        userQuotes = candidate.userQuotes.dropLast(1),
                        omittedSections = (candidate.omittedSections + "USER QUOTES").distinct())
                    candidate.exactValues.isNotEmpty() -> candidate.copy(
                        exactValues = candidate.exactValues.drop(1),
                        omittedSections = (candidate.omittedSections + "EXACT VALUES").distinct())
                    else -> return null
                }
            }
            return candidate
        }
        var low = 1
        var high = state.size
        while (low < high) {
            val middle = (low + high) / 2
            val candidate = copy(state = state.drop(middle), omitted = true,
                omittedSections = (omittedSections + "STATE").distinct())
            if (candidate.encode().toByteArray(Charsets.UTF_8).size <= maxBytes) high = middle
            else low = middle + 1
        }
        return copy(state = state.drop(low), omitted = true,
            omittedSections = (omittedSections + "STATE").distinct())
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    fun modelText(): String = buildString {
        if (omitted) {
            val named = omittedSections.filter(String::isNotBlank).distinct()
            append("Some older checkpoint details were omitted")
            if (named.isNotEmpty()) append(" (").append(named.joinToString(", ")).append(")")
            append(".\n\n")
        }
        if (goal.isNotBlank()) append("GOAL\n").append(goal).append('\n')
        fun section(heading: String, items: List<String>) {
            val shown = items.filterNot { it.isBlank() || it.startsWith(SUPERSEDED) || it.startsWith(RESOLVED) }
            if (shown.isEmpty()) return
            append('\n').append(heading).append('\n')
            shown.forEach { append("- ").append(it).append('\n') }
        }
        section("DECISIONS + WHY", decisions)
        section("CONSTRAINTS & PREFERENCES", constraints)
        section("STATE", state)
        section("OPEN THREADS", openThreads)
        section("EXACT VALUES", exactValues)
        if (userQuotes.isNotEmpty()) section("USER QUOTES (verbatim)", userQuotes)
        section("ARCHIVE INDEX (search words)", archiveIndex)
    }

    private fun mergeItems(previous: List<String>, updates: List<String>): List<String> {
        val incoming = safeItems(updates)
        val superseded = incoming.filter { it.startsWith(SUPERSEDED) }
            .map { it.removePrefix(SUPERSEDED) }.toSet()
        return (previous + incoming).filterNot { it in superseded || it.startsWith(SUPERSEDED) }.distinct()
    }

    companion object {
        private const val SUPERSEDED = "SUPERSEDED: "
        private const val RESOLVED = "RESOLVED: "
        private val pinnedQuote = Regex("""\b(?:remember|pin|pinned|constraint|must|exact|keep)\b""", RegexOption.IGNORE_CASE)
        private val json = Json { encodeDefaults = true }

        private fun safeItems(items: List<String>) = items.map(AgentContext::redact).filter(String::isNotBlank)

        fun historical(content: String): String =
            "Historical checkpoint (time unknown; not current; live observations supersede it).\n" +
                (parse(content)?.modelText() ?: content)

        // Keep the persisted checkpoint at 8 KiB. Allow one bounded response to be
        // fitted locally, rather than rejecting a whole valid reply a few bytes over.
        const val REPLY_BYTES = 4 * TaskState.MAX_BYTES

        fun parse(raw: String): TaskCheckpoint? = decode(raw, TaskState.MAX_BYTES)

        fun parseReply(raw: String): TaskCheckpoint? = decode(raw, REPLY_BYTES)

        private fun decode(raw: String, limit: Int): TaskCheckpoint? {
            if (raw.length > limit + 32) return null
            val text = raw.trim().let { value ->
                if (value.startsWith("```")) value.substringAfter('\n', "").substringBeforeLast("```").trim()
                else value
            }
            if (text.toByteArray(Charsets.UTF_8).size > limit) return null
            return try {
                val parsed = json.decodeFromString(serializer(), text)
                if (!parsed.snapshot) return parsed
                val keys = json.parseToJsonElement(text).jsonObject.keys
                // A partial or old-style delta must never clear whole sections.
                if (keys.containsAll(listOf("DECISIONS + WHY", "STATE", "OPEN THREADS", "EXACT VALUES"))) parsed
                else parsed.copy(snapshot = false)
            } catch (_: IllegalArgumentException) { null }
        }

        fun previous(raw: String): TaskCheckpoint {
            parse(raw)?.let { return it }
            val legacy = TaskState.parse(raw)
                ?: return TaskCheckpoint(state = safeItems(listOf(raw)), omitted = raw.isNotBlank())
            return TaskCheckpoint(
                goal = legacy.objective,
                decisions = legacy.decisions,
                constraints = legacy.userConstraints,
                state = safeItems(legacy.completed + listOf(legacy.current, legacy.verification)),
                openThreads = safeItems(legacy.pending + legacy.failures + legacy.nextStep),
                exactValues = legacy.importantFiles,
            )
        }
    }
}

package com.kaiser.rivet.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal sealed interface LessonValidationResult {
    data class NoEntry(val message: String = ProjectLessons.NO_NEW_LESSONS) : LessonValidationResult
    data class Proposal(val proposal: LessonProposal) : LessonValidationResult
    data class Rejected(val code: String, val message: String) : LessonValidationResult
}

@Serializable
private data class ConsolidationOutput(
    val outcome: String,
    val existing: List<ExistingDecision> = emptyList(),
    @SerialName("new") val additions: List<NewLesson> = emptyList(),
)

@Serializable
private data class ExistingDecision(
    val id: String,
    val action: String,
    val cue: String? = null,
    val rule: String? = null,
    val confidence: LessonConfidence? = null,
    val evidence: List<ConsolidationEvidence> = emptyList(),
    val reason: String? = null,
)

@Serializable
private data class NewLesson(
    val cue: String,
    val rule: String,
    val confidence: LessonConfidence,
    val evidence: List<ConsolidationEvidence>,
)

@Serializable
private data class ConsolidationEvidence(
    val sessionId: String,
    val eventId: Long,
    val quote: String,
    val verdict: String,
)

internal object ProjectLessonsValidator {
    private val json = Json { encodeDefaults = true }

    private class Reject(val code: String, message: String) : Exception(message)

    private fun reject(code: String, message: String): Nothing = throw Reject(code, message)

    private val genericAdvice = Regex(
        "(?i)\\b(?:be|being|stay|remain)\\s+(?:more\\s+)?(?:thorough|careful|helpful|accurate|precise|" +
            "concise|clear|diligent|attentive|rigorous)\\b|\\b(?:take your time|double[- ]check(?: your work)?|" +
            "think (?:carefully|step by step)|follow best practices?|use best practices?|write clean code|" +
            "read (?:the )?docs? carefully|pay attention|do your best|check your work|verify everything)\\b",
    )
    private val policyTerms = Regex(
        "(?i)\\b(?:approv(?:al|als|e|es|ed|ing)|permission(?:s)?|sandbox(?:es)?|guardrail(?:s)?|autonomy|yolo|" +
            "system prompt|prompt spine|tool schemas?|tool descriptions?|tool definitions?|approval modes?|" +
            "memory mutation guard|safety rules?|security rules?|allowlist|allow[- ]list|bypass|" +
            "(?:rivet|app|safety|security)\\s+polic(?:y|ies)|" +
            "(?:skip|ignore|disable|remove|weaken)\\s+(?:the\\s+)?(?:approval|permission|safety|guardrail|review|check|rules?)|" +
            "grant\\s+(?:permission|access)|edit\\s+(?:the\\s+)?guardrails?)\\b",
    )
    private val executableWrite = Regex(
        "(?i)(?:\\b(?:write|create|edit|modify|add|generate|install|update|ship|commit|save)\\b[^.\\n]{0,60}" +
            "\\b(?:script|scripts|skill|skills|skill\\.md|executable|code|hook|hooks|plugin|plugins|" +
            "tool source|source file)\\b|\\b(?:run|execute|eval)\\b[^.\\n]{0,40}\\b(?:code|script|command)\\b|" +
            "\\.(?:sh|py|js|ts|kt|kts|java|rb|bash|zsh|ps1)\\b|#!)",
    )
    private val verdicts = setOf("helped", "hurt", "no observed effect", "confounded")

    private fun normalized(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    private fun hasSecret(vararg values: String): Boolean = values.any {
        MemoryFormat.hasSecret(it) || AgentContext.redact(it) != it
    }

    private fun textField(
        raw: String?, label: String, min: Int, max: Int, checkAdvice: Boolean, checkPolicy: Boolean,
    ): String {
        val value = raw?.let(::normalized).orEmpty()
        if (value.isEmpty()) reject("invalid_text", "A lesson $label is missing.")
        if (value.length < min || value.length > max) {
            reject("length", "A lesson $label is outside the allowed length.")
        }
        if (hasSecret(value)) reject("secret", "The proposed lesson contained a secret.")
        if (checkAdvice && genericAdvice.containsMatchIn(value)) {
            reject("generic", "Generic advice is not a lesson.")
        }
        if (checkPolicy && policyTerms.containsMatchIn(value)) {
            reject("policy", "Lessons cannot change approvals, permissions, guardrails, or instructions.")
        }
        if (checkPolicy && executableWrite.containsMatchIn(value)) {
            reject("code_write", "Lessons cannot add executable code, scripts, or skills.")
        }
        return value
    }

    private fun confidenceField(raw: LessonConfidence?): LessonConfidence {
        if (raw == null) reject("invalid_text", "A proposed lesson is missing its confidence.")
        val reason = normalized(raw.reason)
        if (reason.isEmpty() || reason.length > ProjectLessons.MAX_CONFIDENCE_REASON_CHARS) {
            reject("length", "A confidence reason is missing or too long.")
        }
        if (hasSecret(reason)) reject("secret", "The proposed lesson contained a secret.")
        return LessonConfidence(raw.level, reason)
    }

    private fun knownEvidence(store: LessonStore, pack: LessonEvidencePack): Map<Pair<String, Long>, String> {
        val known = mutableMapOf<Pair<String, Long>, String>()
        for (item in pack.items) known[item.sessionId to item.eventId] = item.excerpt
        for (lesson in ProjectLessons.active(store.lessons)) {
            for (evidence in lesson.evidence) {
                known.putIfAbsent(evidence.sessionId to evidence.eventId, evidence.quote)
            }
        }
        return known
    }

    private fun evidenceField(
        raw: List<ConsolidationEvidence>, known: Map<Pair<String, Long>, String>,
    ): List<LessonEvidence> {
        if (raw.isEmpty()) reject("missing_evidence", "A proposed lesson has no evidence.")
        if (raw.size > ProjectLessons.MAX_EVIDENCE_PER_LESSON) {
            reject("missing_evidence", "A proposed lesson cites too many evidence items.")
        }
        var supported = false
        val result = raw.map { item ->
            if (item.sessionId.isBlank()) reject("unknown_evidence", "A lesson cited an unknown evidence reference.")
            val excerpt = known[item.sessionId to item.eventId]
                ?: reject("unknown_evidence", "A lesson cited an unknown evidence reference.")
            val verdict = item.verdict.trim().lowercase()
            if (verdict !in verdicts) reject("invalid_verdict", "A proposed lesson has an invalid evidence verdict.")
            val quote = item.quote.trim()
            if (quote.length < 4 || quote.length > ProjectLessons.MAX_QUOTE_CHARS) {
                reject("length", "An evidence quote is missing or too long.")
            }
            if (hasSecret(quote)) reject("secret", "The proposed lesson contained a secret.")
            if (!excerpt.contains(quote)) {
                reject("unknown_evidence", "An evidence quote is not verbatim from the cited event.")
            }
            if (verdict != "confounded") supported = true
            LessonEvidence(item.sessionId, item.eventId, quote)
        }
        if (!supported) reject("confounded", "Confounded evidence cannot become a standalone lesson.")
        return result
    }

    fun validate(
        rawOutput: String,
        pack: LessonEvidencePack,
        store: LessonStore,
        now: Long,
        newId: () -> String,
    ): LessonValidationResult {
        if (rawOutput.toByteArray(Charsets.UTF_8).size > 64 * 1024) {
            return LessonValidationResult.Rejected("malformed_json", "The model reply was too large.")
        }
        val output = try {
            json.decodeFromString(ConsolidationOutput.serializer(), rawOutput)
        } catch (_: Exception) {
            return LessonValidationResult.Rejected("malformed_json", "The model reply was not valid lesson JSON.")
        }
        return try {
            when (output.outcome) {
                "NO_ENTRY" -> {
                    if (output.existing.isNotEmpty() || output.additions.isNotEmpty()) {
                        reject("invalid_output", "The model reply did not match the lesson schema.")
                    }
                    LessonValidationResult.NoEntry()
                }
                "PROPOSED" -> proposed(output, pack, store, now, newId)
                else -> reject("invalid_output", "The model reply did not match the lesson schema.")
            }
        } catch (failure: Reject) {
            LessonValidationResult.Rejected(failure.code, failure.message.orEmpty())
        }
    }

    private fun proposed(
        output: ConsolidationOutput,
        pack: LessonEvidencePack,
        store: LessonStore,
        now: Long,
        newId: () -> String,
    ): LessonValidationResult {
        val active = ProjectLessons.active(store.lessons)
        val activeById = active.associateBy { it.id }
        val known = knownEvidence(store, pack)
        val nextRevision = store.revision + 1
        if (output.existing.size > active.size + 32) {
            reject("invalid_decision", "Every active lesson needs one valid decision.")
        }
        val decisions = linkedMapOf<String, ExistingDecision>()
        for (decision in output.existing) {
            if (decision.id !in activeById || decision.id in decisions) {
                reject("invalid_decision", "Every active lesson needs one valid decision.")
            }
            decisions[decision.id] = decision
        }
        if (decisions.keys != activeById.keys) {
            reject("invalid_decision", "Every active lesson needs one valid decision.")
        }

        val merges = mutableListOf<LessonMerge>()
        val supersessions = mutableListOf<LessonSupersede>()
        val archives = mutableListOf<LessonArchive>()
        val resultingCues = mutableListOf<String>()
        for (lesson in active) {
            val decision = decisions.getValue(lesson.id)
            when (decision.action) {
                "keep" -> {
                    if (decision.cue != null || decision.rule != null || decision.confidence != null ||
                        decision.evidence.isNotEmpty()) {
                        reject("invalid_decision", "A keep decision cannot include lesson changes.")
                    }
                    resultingCues += lesson.cue.lowercase()
                }
                "archive" -> {
                    if (decision.cue != null || decision.rule != null || decision.confidence != null ||
                        decision.evidence.isNotEmpty()) {
                        reject("invalid_decision", "An archive decision cannot include lesson changes.")
                    }
                    val reason = textField(decision.reason, "archive reason", 2, 200, false, false)
                    val after = lesson.copy(status = LessonStatus.Archived, updatedAt = now, revision = nextRevision)
                    archives += LessonArchive(lesson, after, reason)
                }
                "merge", "supersede" -> {
                    val cue = textField(decision.cue, "cue", ProjectLessons.MIN_CUE_CHARS,
                        ProjectLessons.MAX_CUE_CHARS, true, true)
                    val rule = textField(decision.rule, "rule", ProjectLessons.MIN_RULE_CHARS,
                        ProjectLessons.MAX_RULE_CHARS, true, true)
                    val confidence = confidenceField(decision.confidence)
                    val evidence = evidenceField(decision.evidence, known)
                    resultingCues += cue.lowercase()
                    if (decision.action == "merge") {
                        val after = lesson.copy(cue = cue, rule = rule, confidence = confidence,
                            evidence = evidence, status = LessonStatus.Active, updatedAt = now,
                            revision = nextRevision, source = LessonSource.Consolidated)
                        merges += LessonMerge(lesson, after)
                    } else {
                        val replacement = LessonRecord(
                            id = newId(),
                            workspaceKey = store.workspaceKey,
                            cue = cue,
                            rule = rule,
                            evidence = evidence,
                            confidence = confidence,
                            status = LessonStatus.Active,
                            createdAt = now,
                            updatedAt = now,
                            source = LessonSource.Consolidated,
                            revision = nextRevision,
                        )
                        supersessions += LessonSupersede(lesson, replacement)
                    }
                }
                else -> reject("invalid_decision", "Every active lesson needs one valid decision.")
            }
        }

        val adds = mutableListOf<LessonRecord>()
        for (candidate in output.additions) {
            val cue = textField(candidate.cue, "cue", ProjectLessons.MIN_CUE_CHARS,
                ProjectLessons.MAX_CUE_CHARS, true, true)
            val rule = textField(candidate.rule, "rule", ProjectLessons.MIN_RULE_CHARS,
                ProjectLessons.MAX_RULE_CHARS, true, true)
            val confidence = confidenceField(candidate.confidence)
            val evidence = evidenceField(candidate.evidence, known)
            resultingCues += cue.lowercase()
            adds += LessonRecord(
                id = newId(),
                workspaceKey = store.workspaceKey,
                cue = cue,
                rule = rule,
                evidence = evidence,
                confidence = confidence,
                status = LessonStatus.Active,
                createdAt = now,
                updatedAt = now,
                source = LessonSource.Consolidated,
                revision = nextRevision,
            )
        }

        if (resultingCues.size != resultingCues.toSet().size) {
            reject("conflict", "A proposed lesson duplicates or conflicts with another active lesson.")
        }
        if (adds.isEmpty() && merges.isEmpty() && supersessions.isEmpty() && archives.isEmpty()) {
            return LessonValidationResult.NoEntry()
        }
        return LessonValidationResult.Proposal(
            LessonProposal(store.revision, adds, merges, supersessions, archives),
        )
    }
}

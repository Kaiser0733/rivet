package com.kaiser.rivet.storage

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kaiser.rivet.agent.StarterBrief
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.PresentedFile
import com.kaiser.rivet.agent.PresentationHistory
import com.kaiser.rivet.ui.chat.presentedFilesForTurns
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.provider.ProviderType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CodingSessionsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun reset() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
    }

    @Test fun reopenRemembersOnlyCorrelatedPresentationsBeyondTheVisibleHistory() = runBlocking {
        val store = CodingSessions(app)
        val id = store.load().id!!
        val path = "draft.md"
        fun result(callId: String, hash: Char) = AgentToolResult(callId, "present", """{"presented":1}""",
            presentedFiles = listOf(PresentedFile(path, "Draft", hash.toString().repeat(64))))
        fun exchange(r: AgentToolResult) = listOf(
            AgentMessage.assistant("", listOf(AgentToolCall(r.callId, r.name, "{}"))), AgentMessage.tools(listOf(r)))
        val first = result("first", 'a')
        val orphan = first.copy(presentedFiles = result("stray", 'b').presentedFiles)
        val history = listOf(AgentMessage.user("Make a draft")) + exchange(first) +
            AgentMessage.user("Preview") + AgentMessage.tools(listOf(orphan)) + AgentMessage.assistant("Done.")
        store.save(history, false, id)
        val reopened = CodingSessions(app)
        reopened.load(id)
        assertEquals(mapOf(0 to listOf(path)), presentedFilesForTurns(reopened.recent(id))
            .mapValues { (_, cards) -> cards.map { it.path } })
        assertEquals(first.presentedFiles.single().sha256, reopened.presentedHash(id, path))

        val tracker = PresentationHistory { reopened.presentedHash(id, it) }
        val repeat = tracker.mark(result("repeat", 'a'))
        val edit = tracker.mark(result("edit", 'b'))
        assertTrue(repeat.presentedFiles.single().unchanged)
        assertFalse(edit.presentedFiles.single().unchanged)
        val later = history + List(100) { AgentMessage.user("Check $it") } + AgentMessage.user("Again") +
            exchange(repeat) + AgentMessage.user("Revised") + exchange(edit) + AgentMessage.assistant("Done.")
        reopened.save(later, false, id)
        val again = CodingSessions(app)
        again.load(id)
        val visible = again.recent(id)
        val revised = visible.indexOf(AgentMessage.user("Revised"))
        assertEquals(mapOf(revised to listOf(path)), presentedFilesForTurns(visible)
            .mapValues { (_, cards) -> cards.map { it.path } })
        assertEquals(edit.presentedFiles.single().sha256, again.presentedHash(id, path))
        again.clear(id)
        assertEquals(null, again.presentedHash(id, path))
    }

    @Test fun archiveCanFindRawFactsAndOldCheckpointLayers() = runBlocking {
        val store = CodingSessions(app)
        store.load()
        val id = store.create(null).id!!
        val first = AgentMessage.user("The code word is monsoon-42 and the number is 5000.")
        val second = AgentMessage.user("Tell a story.")
        val history = listOf(first, AgentMessage.assistant("Got it."), second)
        store.save(history, false)
        val compacted = store.compact(history, listOf(second), "Banyan is the old topic.", null, id)
        store.compact(compacted, listOf(second), "Cedar is the new topic.", null, id)
        val reopened = CodingSessions(app)
        val hits = reopened.searchArchive(id, listOf("code word"))
        assertEquals(1, hits.first().turn)
        assertTrue(hits.first().match.contains("monsoon-42"))
        assertTrue(hits.first().match.contains("5000"))
        assertTrue(hits.first().nearby.any { it.contains("Tell a story") })
        assertEquals("Checkpoint", reopened.searchArchive(id, listOf("banyan")).single().source)
        assertEquals("Checkpoint", reopened.searchArchive(id, listOf("cedar")).single().source)
        reopened.pinArchive(id, hits)
        assertTrue(CodingSessions(app).archiveTail(id).contains("monsoon-42"))
        val another = reopened.create(null).id!!
        assertTrue(reopened.searchArchive(another, listOf("code word")).isEmpty())
    }

    @Test fun meterAnchorsACompactedProjectionToTheLastMatchingReport() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val full = listOf(AgentMessage.user("x".repeat(6000)), AgentMessage.assistant("Done"))
        val compacted = listOf(AgentMessage.user("Short checkpoint"), full.last())
        val before = com.kaiser.rivet.provider.AgentRequest("m", full, "system", com.kaiser.rivet.provider.ReasoningLevel.Default, emptyList())
        val after = before.copy(messages = compacted)
        val budget = com.kaiser.rivet.agent.ContextBudget
        sessions.recordUsage(id, "normal", "p", "m", AgentUsage(inputTokens = 4000), full,
            "system", endpoint = "same")
        sessions.recordUsage(id, "compaction-1", "p", "m", AgentUsage(inputTokens = 8000), full,
            "system", endpoint = "same")

        assertEquals(4000L, sessions.contextMeterTokens(id, "p", "same", before))
        assertEquals(4000 + budget.estimateRequestTokens(after) - budget.estimateRequestTokens(before),
            sessions.contextMeterTokens(id, "p", "same", after))
        assertEquals(budget.estimateRequestTokens(after), sessions.contextMeterTokens(id, "p", "other", after))
    }

    @Test fun starterSessionKeepsItsBriefOffTheReloadedTranscript() = runBlocking {
        val store = CodingSessions(app)
        store.load()
        val workspace = "content://example/tree/starter"
        val brief = "Ask which problem the user wants to solve."
        val event = StarterBrief.event(workspace, brief)
        val session = store.create(workspace, "Find a billion-dollar idea", event)

        val reopened = CodingSessions(app)
        val selected = reopened.select(requireNotNull(session.id))
        assertEquals(listOf(event), selected.messages)
        assertEquals(emptyList<AgentMessage>(), reopened.recent(requireNotNull(session.id)))
        assertTrue(modelMessages(selected.messages, workspace, enforceWorkspace = true).single().text.contains(brief))
    }

    @Test fun automaticTitleEligibilityIsNewSessionOnlyAndConsumedOnceAcrossRestart() = runBlocking {
        val sessions = CodingSessions(app)
        val legacy = sessions.load().id!!
        sessions.rename(legacy, "New session")
        assertFalse(sessions.claimAutoTitle(legacy))
        val created = sessions.create(null).id!!
        val restored = CodingSessions(app)
        assertTrue(restored.claimAutoTitle(created))
        assertFalse(sessions.claimAutoTitle(created))
        assertTrue(restored.renameIfCurrentTitle(created, "New session", "Fix Login Crash"))
        sessions.rename(created, "My manual title")
        assertFalse(restored.renameIfCurrentTitle(created, "New session", "AI title"))
        assertEquals("My manual title", sessions.load().title)
        val manualDefault = sessions.create(null).id!!
        assertTrue(sessions.claimAutoTitle(manualDefault))
        sessions.rename(manualDefault, "New session")
        assertFalse(restored.renameIfCurrentTitle(manualDefault, "New session", "AI title"))
        val existing = sessions.create(null).id!!
        sessions.save(listOf(AgentMessage.user("Previous task")), false)
        assertFalse(restored.claimAutoTitle(existing))
        sessions.clear()
        assertFalse(sessions.claimAutoTitle(existing))
    }


    @Test fun promotedWorkerTranscriptAppearsExactlyOnceAndKeepsItsSummary() = runBlocking {
        val sessions = CodingSessions(app)
        val workspace = "tree"
        val events = listOf(
            AgentMessage.user("Inspect the parser"),
            AgentMessage.assistant("I found the null branch."),
        )
        val id = sessions.importSession(
            workspaceId = workspace,
            title = "Subagent · Inspect the parser",
            events = events,
            active = events,
            summary = "Worker compacted notes",
        )
        assertEquals(1, sessions.list().count { it.id == id })
        val promoted = sessions.select(id)
        assertEquals("Subagent · Inspect the parser", promoted.title)
        assertEquals(events, promoted.messages)
        assertEquals("Worker compacted notes", promoted.summary)
        assertEquals(events.size, sessions.fullEventCount(id))
        assertFalse(sessions.claimAutoTitle(id))
    }

    @Test fun turnDurationsSurviveReloadAndFallBackToStoredTimestamps() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create("tree").id!!
        sessions.recordTurnMetric(id, turnIndex = 0, durationMs = 4200L, startedAt = null, endedAt = null)
        sessions.recordTurnMetric(id, turnIndex = 1, durationMs = null,
            startedAt = 10_000L, endedAt = 16_500L)
        sessions.recordTurnMetric(id, turnIndex = 2, durationMs = null,
            startedAt = 20_000L, endedAt = 20_500L)
        assertEquals(mapOf(0 to 4200L, 1 to 6500L, 2 to 500L), CodingSessions(app).turnDurations(id))
    }

    @Test fun titleUsageCountsButCannotReplaceCodingContextAnchor() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create(null).id!!
        val messages = listOf(AgentMessage.user("Fix it"))
        sessions.save(messages, false)
        sessions.recordUsage(id, "turn", "p", "m", AgentUsage(4000, 4), messages, "system")
        sessions.recordUsage(id, "title-turn", "p", "m", AgentUsage(10, 3), messages, "system")
        assertEquals(4000L, sessions.contextEstimate(id, "p", "m", messages, "system").tokens)
        assertEquals(1, sessions.usage(id).titleRequests)
        assertEquals(4010L, sessions.usage(id).reportedInputTokens)
        assertTrue(sessions.usage(id).diagnostics().contains("Title-generation requests: 1"))
        assertEquals(messages, sessions.load().messages)
        assertEquals(1, sessions.fullEventCount(id))
    }

    @Test fun workerUsageCountsInTotalsButCannotHijackAnchorOrLatest() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create(null).id!!
        val messages = listOf(AgentMessage.user("Fix it"))
        sessions.save(messages, false)
        sessions.recordUsage(id, "turn", "p", "m", AgentUsage(4000, 4), messages, "system")
        sessions.recordUsage(id, "worker-w1-1", "p", "m", AgentUsage(120, 15), messages, "system")

        assertEquals(4000L, sessions.contextEstimate(id, "p", "m", messages, "system").tokens)
        val usage = sessions.usage(id)
        assertEquals(4000L, usage.latestInputTokens)
        assertEquals(4000L, usage.latestUsage?.inputTokens)
        assertEquals(4120L, usage.reportedInputTokens)
        assertEquals(19L, usage.reportedOutputTokens)
        assertEquals(2, usage.reportedRequests)
    }

    @Test fun contextEventsSurviveReloadAndDoNotOccupyVisibleHistory() = runBlocking {
        val sessions = CodingSessions(app)
        val selected = sessions.create("tree")
        val guidance = com.kaiser.rivet.agent.InternalContext(kind = "project", workspaceId = "tree", scope = "AGENTS.md",
            content = "Use Kotlin", digest = com.kaiser.rivet.agent.InternalContext.digest("Use Kotlin")).event()
        val user = AgentMessage.user("Inspect")
        sessions.save(listOf(guidance, user), false)
        val restored = CodingSessions(app).load()
        assertEquals(listOf(guidance, user), restored.messages)
        assertEquals(listOf(user), sessions.recent(selected.id!!))
        assertEquals(2, sessions.fullEventCount(selected.id))
    }

    @Test fun compactionStoresStableSummaryAndRequiredProjectSnapshotWithoutChangingHistory() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create("tree").id!!
        val guidance = com.kaiser.rivet.agent.InternalContext(kind = "project", workspaceId = "tree", scope = "src/AGENTS.md",
            content = "Nested rule", digest = com.kaiser.rivet.agent.InternalContext.digest("Nested rule"), order = 1).event()
        val original = listOf(guidance, AgentMessage.user("Old task"), AgentMessage.assistant("Old answer"),
            AgentMessage.user("Continue"), AgentMessage.assistant("", listOf(AgentToolCall("read", "read_file", "{}"))),
            AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "{}"))))
        sessions.save(original, false)
        val projected = sessions.compact(original, original.takeLast(3), "{\"objective\":\"Continue\"}")
        assertEquals(1, projected.count { it.internalContext?.kind == "summary" })
        assertEquals(1, projected.count { it.internalContext?.kind == "project_snapshot" })
        assertTrue(AgentContext.validGroups(projected))
        assertEquals(original.size, sessions.fullEventCount(id))
        val restored = CodingSessions(app).load()
        assertEquals(projected, restored.messages)
        assertEquals("Nested rule", com.kaiser.rivet.agent.ProjectContext.current(restored.messages, "tree")
            .getValue("src/AGENTS.md").content)
        val next = projected + AgentMessage.user("Next step")
        sessions.save(next, false)
        assertEquals(projected, sessions.load().messages.take(projected.size))
        assertEquals(original.filter { it.role != com.kaiser.rivet.agent.AgentRole.Context } + AgentMessage.user("Next step"),
            sessions.recent(id))
    }

    @Test fun reportedAnchorSurvivesAppendStableUserTurnsButOldWrapperDoesNot() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val context = com.kaiser.rivet.agent.InternalContext.summary("Task notes", null)
        val first = AgentMessage.user("Inspect")
        val stable = com.kaiser.rivet.agent.modelMessages(listOf(context, first))
        sessions.recordUsage(id, "turn1", "provider", "model", AgentUsage(inputTokens = 1000), stable, "system")
        val next = stable + AgentMessage.assistant("Inspected") + AgentMessage.user("Edit")
        val anchored = sessions.contextEstimate(id, "provider", "model", next, "system")
        val baseEstimate = com.kaiser.rivet.agent.ContextBudget.estimateRequestTokens(
            com.kaiser.rivet.provider.AgentRequest("model", stable, "system", com.kaiser.rivet.provider.ReasoningLevel.Default, emptyList()))
        val nextEstimate = com.kaiser.rivet.agent.ContextBudget.estimateRequestTokens(
            com.kaiser.rivet.provider.AgentRequest("model", next, "system", com.kaiser.rivet.provider.ReasoningLevel.Default, emptyList()))
        assertEquals(1000L + nextEstimate - baseEstimate, anchored.tokens)
        val rewritten = next.toMutableList().also { it[1] = first.copy(text = "New wrapper around Inspect") }
        assertNotEquals(anchored.tokens, sessions.contextEstimate(id, "provider", "model", rewritten, "system").tokens)
    }

    @Test fun contextCannotSplitPendingToolResultsAndInterruptedRecoveryRemainsCorrelated() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create("tree").id!!
        val call = AgentMessage.assistant("", listOf(AgentToolCall("pending", "read_file", "{}")))
        sessions.save(listOf(AgentMessage.user("Inspect"), call), true)
        try {
            sessions.save(listOf(AgentMessage.user("Inspect"), call,
                com.kaiser.rivet.agent.InternalContext.summary("Notes", "tree")), true)
            throw AssertionError("Context split a pending protocol pair")
        } catch (_: IllegalArgumentException) { }
        val recovered = CodingSessions(app).load()
        assertEquals(listOf("pending"), recovered.messages.last().toolResults.map { it.callId })
        assertTrue(AgentContext.validGroups(recovered.messages))
        assertEquals(3, sessions.fullEventCount(id))
    }

    @Test fun usageDiagnosticsSeparateCompactionAndKeepUnknownCategoriesAfterRestart() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(100, 20, 80, 12, 120, 10),
            providerType = ProviderType.OpenRouter)
        sessions.recordUsage(id, "compaction-turn", "provider", "model", AgentUsage(5, 2, 7, null, null, 3),
            providerType = ProviderType.Anthropic)
        sessions.recordUsage(id, "unknown", "provider", "model", null)
        val usage = CodingSessions(app).usage(id)
        assertEquals(105L, usage.reportedInputTokens)
        assertEquals(87L, usage.cacheReadTokens)
        assertEquals(13L, usage.cacheCreationTokens)
        assertEquals(115L, usage.contextInputTokens)
        assertEquals(12L, usage.reasoningTokens)
        assertEquals(1, usage.compactionRequests)
        assertEquals(5L, usage.compaction?.inputTokens)
        assertEquals(7L, usage.compaction?.cacheReadTokens)
        assertEquals(3L, usage.compaction?.cacheCreationTokens)
        assertEquals(1, usage.unknownRequests)
        assertEquals(null, usage.latestUsage?.inputTokens)
        val text = usage.diagnostics()
        assertTrue(text.contains("Compaction cache creation/write: 3"))
        assertTrue(text.contains("Latest input: Not reported"))
        assertFalse(text.contains("%"))
        assertFalse(text.contains("provider-id"))
        assertFalse(text.contains("model"))
    }

    @Test fun usageAnchorInvalidatesWhenReasoningEnvironmentChanges() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val messages = listOf(AgentMessage.user("Inspect"))
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(1000), messages, "Policy",
            reasoning = com.kaiser.rivet.provider.ReasoningLevel.High)
        assertEquals(1000L, sessions.contextEstimate(id, "provider", "model", messages, "Policy",
            reasoning = com.kaiser.rivet.provider.ReasoningLevel.High).tokens)
        assertNotEquals(1000L, sessions.contextEstimate(id, "provider", "model", messages, "Policy",
            reasoning = com.kaiser.rivet.provider.ReasoningLevel.Default).tokens)
    }

    @Test fun invalidProjectionRecoveryKeepsGuidanceOlderThanRecentCanonicalTail() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.create("tree").id!!
        val guidance = com.kaiser.rivet.agent.InternalContext(kind = "project", workspaceId = "tree",
            scope = "AGENTS.md", content = "Preserve the root rule", digest = com.kaiser.rivet.agent.InternalContext.digest("Preserve the root rule")).event()
        val full = listOf(guidance) + (0..300).map { AgentMessage.user("Request $it") }
        sessions.save(full, false)
        sessions.compact(full, full.takeLast(1), "Task state")
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE sessions SET summary='Invalid replacement' WHERE id=?", arrayOf(id))
        }
        val restored = CodingSessions(app).load()
        assertEquals("", restored.summary)
        assertEquals("Preserve the root rule", com.kaiser.rivet.agent.ProjectContext.current(restored.messages, "tree")
            .getValue("AGENTS.md").content)
        assertEquals(full.size, sessions.fullEventCount(id))
        assertEquals(restored.messages, CodingSessions(app).load().messages)
    }

    @Test fun compactionDropsRawEventsBeyondThePerSessionBudget() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(
            AgentMessage.user("old question"),
            AgentMessage.assistant("old answer"),
            AgentMessage.user("new question"),
            AgentMessage.assistant("new answer"),
        )
        sessions.save(history, false)
        sessions.maxEventsPerSession = 3

        val projected = sessions.compact(history, history.takeLast(1), "Kept summary", null, id)

        val reopened = CodingSessions(app)
        assertTrue(sessions.fullEventCount(id) <= 3)
        assertEquals(projected, reopened.load().messages)
        assertEquals(listOf(history[0], history[2], history[3]), reopened.recent(id))
    }

    @Test fun laterSavesTrimOnlySummarizedRowsAndReplayOnlyNewEvents() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("old"), AgentMessage.assistant("old answer"),
            AgentMessage.user("current"), AgentMessage.assistant("current answer"))
        sessions.save(history, false)
        val retained = sessions.compact(history, history.takeLast(2), "Old question answered", null, id)
        assertEquals(history, sessions.recent(id))

        val reopened = CodingSessions(app).apply { maxEventsPerSession = 4 }
        val followUp = AgentMessage.user("one more thing")
        reopened.save(retained + followUp, true, id)
        val restored = CodingSessions(app)
        assertEquals(retained + followUp, restored.load(id).messages)
        assertEquals(listOf(history.first()) + history.takeLast(2) + followUp, restored.recent(id))
    }

    @Test fun successiveCompactionsKeepBothNoticesAndUserRowsInOrder() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val firstTurn = listOf(AgentMessage.user("one"), AgentMessage.assistant("one answer"))
        val secondTurn = listOf(AgentMessage.user("two"), AgentMessage.assistant("two answer"))
        val thirdTurn = listOf(AgentMessage.user("three"), AgentMessage.assistant("three answer"))
        val attempt = ContextAttempt("manual", "estimated", 8_000, 2_000, "provider", "model")
        val notice = InternalContext.compactionNotice(null, 2_000)
        sessions.save(firstTurn + secondTurn, false)
        val first = sessions.compact(firstTurn + secondTurn, secondTurn, "First turn", attempt, id)
        sessions.save(first + thirdTurn, false, id)
        sessions.maxEventsPerSession = 3
        val second = sessions.compact(first + thirdTurn, thirdTurn, "First two turns", attempt, id)

        val reopened = CodingSessions(app)
        assertEquals(second, reopened.load(id).messages)
        assertEquals(listOf(firstTurn.first(), secondTurn.first(), notice) + thirdTurn + notice, reopened.recent(id))
    }

    @Test fun rewritingAnExistingSummaryDoesNotEraseUncoveredHistory() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("first"), AgentMessage.assistant("long answer"),
            AgentMessage.user("current"))
        sessions.save(history, false)
        val projected = sessions.compact(history, history, "Existing summary")
        sessions.maxEventsPerSession = 1
        val fallback = sessions.compact(projected, history.takeLast(1), "Existing summary")

        val reopened = CodingSessions(app)
        assertEquals(fallback, reopened.load(id).messages)
        assertEquals(history, reopened.recent(id))
    }

    @Test fun ambiguousCopiesInAnImportedProjectionAreNotTrimEvidence() = runBlocking {
        val sessions = CodingSessions(app)
        val same = AgentMessage.assistant("done")
        val history = listOf(AgentMessage.user("first"), same, same, AgentMessage.user("current"))
        val active = listOf(history.first(), same, history.last())
        val id = sessions.importSession(null, "Worker", history, active)
        sessions.maxEventsPerSession = 1
        val projected = sessions.compact(active, listOf(history.last()), "Earlier worker exchange", null, id)

        val reopened = CodingSessions(app)
        assertEquals(projected, reopened.load(id).messages)
        assertEquals(history, reopened.recent(id))
    }

    @Test fun compactingOverTwoThousandEventsKeepsTheCurrentTurnAndAllUserRows() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val old = listOf(AgentMessage.user("first question"), AgentMessage.assistant("old answer"))
        val current = listOf(AgentMessage.user("message sent during work")) +
            (1..2_000).map { AgentMessage.assistant("event $it") }
        sessions.save(old + current, false)
        val projected = sessions.compact(old + current, listOf(current.first(), current.last()), "Old work", null, id)

        val reopened = CodingSessions(app)
        assertEquals(projected, reopened.load(id).messages)
        assertEquals(current.size + 1, reopened.fullEventCount(id))
        assertEquals(current.takeLast(100), reopened.recent(id))
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT payload FROM events WHERE session_id=? ORDER BY id LIMIT 3", arrayOf(id)).use { c ->
                val first = buildList { while (c.moveToNext()) add(Json.decodeFromString(AgentMessage.serializer(), c.getString(0))) }
                assertEquals(listOf(old.first()) + current.take(2), first)
            }
        }
    }

    @Test fun queuedPromptsSurviveReopenAndConsumeWithTheTranscript() = runBlocking {
        val store = CodingSessions(app)
        val id = requireNotNull(store.load().id)
        val original = listOf(AgentMessage.user("First"), AgentMessage.assistant("First answer"))
        store.save(original, interrupted = false, expectedSessionId = id)
        val queued = AgentMessage.user("Next")
        val inboxId = store.enqueueComposerMessage(id, queued)

        val reopened = CodingSessions(app)
        assertEquals(listOf(ComposerInboxItem(inboxId, queued)), reopened.composerInbox(id))
        assertEquals(original, reopened.recent(id))
        try {
            reopened.save(listOf(queued), interrupted = true, expectedSessionId = id, inboxItemId = inboxId)
            throw AssertionError("Changed transcript prefix must fail")
        } catch (_: IllegalStateException) { }
        assertEquals(listOf(ComposerInboxItem(inboxId, queued)), reopened.composerInbox(id))

        reopened.save(original + queued, interrupted = true, expectedSessionId = id, inboxItemId = inboxId)
        assertEquals(original + queued, reopened.recent(id))
        assertTrue(reopened.composerInbox(id).isEmpty())
        assertTrue(CodingSessions(app).load(id).interrupted)
    }

    @Test fun storageThresholdWarnsWithoutDeletingAnyConversation() = runBlocking {
        var notice: String? = null
        val sessions = CodingSessions(app) { notice = it }
        sessions.load()
        sessions.create(null)
        sessions.create(null)
        sessions.maxDatabaseBytes = 1

        sessions.list()

        assertEquals(3, sessions.list().size)
        assertTrue(notice.orEmpty(), notice.orEmpty().contains("History"))
    }

    @Test fun reportedZeroAndUnavailableUsageStayDistinguishable() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        assertEquals(null, sessions.usage(id).reportedInputTokens)
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(0, 0))
        val usage = sessions.usage(id)
        assertEquals(0L, usage.reportedInputTokens)
        assertEquals(0L, usage.reportedOutputTokens)
        assertEquals(1, usage.reportedRequests)
        assertEquals(0, usage.unknownRequests)
        assertTrue(usage.diagnostics().contains("Raw input: 0"))
        assertTrue(usage.diagnostics().contains("Output: 0"))
    }

    @Test fun oldTranscriptMigratesOnceAndRemainsInDataStore() = runBlocking {
        val original = listOf(
            AgentMessage.user("modify this file"),
            AgentMessage.assistant("", listOf(AgentToolCall("c1", "read_file", "{}"))),
            AgentMessage.tools(listOf(AgentToolResult("c1", "read_file", "{\"content\":\"ok\"}"))),
        )
        val legacy = AgentSessionStore(app)
        legacy.save(original, interrupted = true)
        val sessions = CodingSessions(app)

        val migrated = sessions.load()
        assertEquals(original, migrated.messages)
        assertTrue(migrated.interrupted)
        assertEquals(1, sessions.list().size)
        assertEquals(original, legacy.load().messages)

        val reopened = CodingSessions(app)
        assertEquals(original, reopened.load().messages)
        assertEquals(1, reopened.list().size)
    }

    @Test fun preAgentChatHistorySurvivesBothMigrationsAndSqliteRestart() = runBlocking {
        val payload = """[{"role":"User","text":"old question"},{"role":"Assistant","text":"old answer"}]"""
        app.chatData.edit {
            it.remove(booleanPreferencesKey("agent_migrated"))
            it[stringPreferencesKey("messages")] = payload
        }

        val imported = CodingSessions(app).load()
        assertEquals(listOf("old question", "old answer"), imported.messages.map { it.text })
        assertEquals(listOf(AgentMessage.user("old question"), AgentMessage.assistant("old answer")),
            imported.messages)
        assertEquals(payload, app.chatData.data.first()[stringPreferencesKey("messages")])
        assertEquals(imported.messages, CodingSessions(app).load().messages)
        assertEquals(1, CodingSessions(app).list().size)
    }

    @Test fun interruptedToolCallGetsOneCorrelatedUnknownResultOnRestart() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("pending-1", "write_file", "{}")
        val pending = listOf(AgentMessage.user("edit"), AgentMessage.assistant("", listOf(call)))
        sessions.save(pending, interrupted = true)

        val restored = CodingSessions(app).load()
        assertTrue(restored.interrupted)
        assertEquals(3, restored.messages.size)
        val result = restored.messages.last().toolResults.single()
        assertEquals(call.id, result.callId)
        assertEquals(call.name, result.name)
        assertTrue(result.error)
        assertTrue(result.content.contains("outcome is unknown"))
        assertEquals(3, CodingSessions(app).fullEventCount(id))
        assertEquals(3, CodingSessions(app).load().messages.size)
        sessions.markInterrupted(false)
        assertEquals(3, CodingSessions(app).load().messages.size)
    }

    @Test fun danglingToolCallCannotBeMarkedClean() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("pending", "create_file", "{}")
        val pending = listOf(AgentMessage.user("create"), AgentMessage.assistant("", listOf(call)))
        sessions.save(pending, interrupted = false)
        assertTrue(sessions.list().single { it.id == id }.interrupted)

        sessions.markInterrupted(false)

        assertTrue(sessions.list().single { it.id == id }.interrupted)
        assertEquals(pending, sessions.recent(id))
    }

    @Test fun oldCleanFlagOrphanIsRecoveredWithoutReplayingItsTool() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("old-pending", "write_file", "{}")
        sessions.save(listOf(AgentMessage.user("edit"), AgentMessage.assistant("", listOf(call))), true)
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE sessions SET interrupted=0 WHERE id=?", arrayOf(id))
        }

        val restored = CodingSessions(app).load()

        assertTrue(restored.interrupted)
        assertEquals(call.id, restored.messages.last().toolResults.single().callId)
        assertTrue(restored.messages.last().toolResults.single().content.contains("outcome is unknown"))
        assertEquals(3, CodingSessions(app).fullEventCount(id))
        assertEquals(3, CodingSessions(app).load().messages.size)
    }

    @Test fun pendingToolCallCannotBeBuriedByANewUserEvent() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("pending", "create_file", "{}")
        val pending = listOf(AgentMessage.user("create"), AgentMessage.assistant("", listOf(call)))
        sessions.save(pending, interrupted = true)

        try {
            sessions.save(pending + AgentMessage.user("continue"), interrupted = false)
            error("A new event must not bury an unresolved tool call")
        } catch (_: IllegalArgumentException) { }

        assertEquals(pending, sessions.recent(id))
        assertTrue(sessions.list().single { it.id == id }.interrupted)
        assertEquals(2, sessions.fullEventCount(id))
        assertEquals(call.id, sessions.load().messages.last().toolResults.single().callId)
    }

    @Test fun interruptedRecoveryAtActiveLimitPreservesPriorValidSummary() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val initial = listOf(AgentMessage.user("Older task"), AgentMessage.assistant("Done"),
            AgentMessage.user("Continue"))
        sessions.save(initial, interrupted = false)
        val checkpointed = sessions.compact(initial, listOf(initial.last()), "Keep the earlier objective")
        val call = AgentToolCall("pending", "write_file", "{}")
        val synthetic = AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
            AgentToolError.content("interrupted"), error = true, summary = "Interrupted write_file")))
        fun pending(size: Int) = checkpointed + listOf(AgentMessage.user("x".repeat(size)),
            AgentMessage.assistant("", listOf(call)))
        var low = 0
        var high = 1_000_000
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (AgentSessionCodec.fits(pending(middle), "Keep the earlier objective".toByteArray().size))
                low = middle else high = middle - 1
        }
        val nearLimit = pending(low)
        sessions.save(nearLimit, interrupted = true)

        val firstLoad = CodingSessions(app).load()
        val secondLoad = CodingSessions(app).load()

        assertTrue(firstLoad.interrupted)
        assertEquals("Keep the earlier objective", firstLoad.summary)
        assertEquals("Keep the earlier objective", secondLoad.summary)
        assertEquals("summary", secondLoad.messages.first().internalContext?.kind)
        assertEquals(call.id, secondLoad.messages.last().toolResults.single().callId)
        assertTrue("the active projection keeps the user turn it can fit",
            secondLoad.messages.any { it.role == AgentRole.User && it.text.startsWith("x") })
        assertEquals("the pending call gets exactly one recovered result",
            1, sessions.recent(id).last().toolResults.count { it.callId == call.id })
        assertEquals(6, sessions.fullEventCount(id))
    }

    @Test fun migratedInterruptedToolCallIsRecoveredWithoutRerunningIt() = runBlocking {
        val call = AgentToolCall("legacy-pending", "run_command", "{}")
        AgentSessionStore(app).save(listOf(AgentMessage.user("run"),
            AgentMessage.assistant("", listOf(call))), interrupted = true)
        val migrated = CodingSessions(app).load()
        assertEquals(call.id, migrated.messages.last().toolResults.single().callId)
        assertTrue(migrated.messages.last().toolResults.single().error)
        assertEquals(3, CodingSessions(app).fullEventCount(migrated.id!!))
    }

    @Test fun newChatReusesTheEmptyDraftWithoutPublishingItToRecents() = runBlocking {
        val sessions = CodingSessions(app)
        val existing = sessions.load().id!!
        sessions.save(listOf(AgentMessage.user("keep this chat")), interrupted = false)
        val draft = sessions.create("tree", reuseEmpty = true).id!!
        val localDrafts = com.kaiser.rivet.chat.withDraft(emptyMap(), draft, "unsent work")
        assertEquals(draft, sessions.create("tree", reuseEmpty = true).id)
        assertEquals(listOf(existing), sessions.list().filter { it.hasMessages }.map { it.id })
        sessions.select(existing)
        val reopened = sessions.create("tree", reuseEmpty = true).id
        assertEquals(draft, reopened)
        assertEquals("unsent work", com.kaiser.rivet.chat.draftFor(localDrafts, reopened))
        sessions.save(listOf(AgentMessage.user("first message")), interrupted = false)
        assertEquals(setOf(existing, draft), sessions.list().filter { it.hasMessages }.map { it.id }.toSet())
        assertNotEquals(draft, sessions.create("tree", reuseEmpty = true).id)
    }

    @Test fun sessionsResumeIndependentlyAndDeletionIsIsolated() = runBlocking {
        val sessions = CodingSessions(app)
        val first = sessions.load()
        val firstId = first.id!!
        sessions.save(listOf(AgentMessage.user("first")), interrupted = false)
        val second = sessions.create("content://test/workspace")
        val secondId = second.id!!
        assertNotEquals(firstId, secondId)
        sessions.save(listOf(AgentMessage.user("second")), interrupted = true)
        assertEquals("content://test/workspace", sessions.load().workspaceId)
        assertEquals(listOf("second"), sessions.recent(secondId).map { it.text })

        assertEquals("first", sessions.select(firstId).messages.single().text)
        sessions.rename(firstId, "Project work")
        assertEquals("Project work", sessions.list().first { it.id == firstId }.title)
        sessions.delete(secondId)
        assertEquals("first", sessions.load().messages.single().text)
        assertFalse(sessions.load().interrupted)
        assertEquals(1, sessions.list().size)
    }

    @Test fun pinnedSessionsPersistSortFirstAndRemainResumableAndDeletable() = runBlocking {
        val sessions = CodingSessions(app)
        val firstId = sessions.load().id!!
        sessions.rename(firstId, "First")
        val secondId = sessions.create(null).id!!
        val thirdId = sessions.create(null).id!!
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE sessions SET updated_at=100 WHERE id=?", arrayOf(firstId))
            db.execSQL("UPDATE sessions SET updated_at=300 WHERE id=?", arrayOf(secondId))
            db.execSQL("UPDATE sessions SET updated_at=200 WHERE id=?", arrayOf(thirdId))
        }

        sessions.setPinned(firstId, true)
        sessions.setPinned(secondId, true)

        val reopened = CodingSessions(app)
        val rows = reopened.list()
        assertEquals(listOf(secondId, firstId, thirdId), rows.map { it.id })
        assertTrue(rows[0].pinned)
        assertTrue(rows[1].pinned)
        assertFalse(rows[2].pinned)
        assertEquals(firstId, reopened.select(firstId).id)

        reopened.rename(firstId, "Renamed")
        reopened.delete(secondId)
        assertEquals("Renamed", reopened.list().first { it.id == firstId }.title)
        assertEquals(listOf(firstId, thirdId), reopened.list().map { it.id })
        assertTrue(reopened.list().first { it.id == firstId }.pinned)
    }

    @Test fun deletingActiveSessionFallsBackByActivityRegardlessOfPinState() = runBlocking {
        val sessions = CodingSessions(app)
        val olderPinnedId = sessions.load().id!!
        val newerUnpinnedId = sessions.create(null).id!!
        val activeId = sessions.create(null).id!!
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE sessions SET updated_at=100 WHERE id=?", arrayOf(olderPinnedId))
            db.execSQL("UPDATE sessions SET updated_at=300 WHERE id=?", arrayOf(newerUnpinnedId))
            db.execSQL("UPDATE sessions SET updated_at=400 WHERE id=?", arrayOf(activeId))
        }
        sessions.setPinned(olderPinnedId, true)
        assertEquals(100L, sessions.list().first { it.id == olderPinnedId }.updatedAt)
        assertEquals(300L, sessions.list().first { it.id == newerUnpinnedId }.updatedAt)

        val selected = sessions.delete(activeId)

        assertEquals(newerUnpinnedId, selected.id)
        assertEquals(listOf(olderPinnedId, newerUnpinnedId), sessions.list().map { it.id })
    }

    @Test fun unreadableSessionCannotReplaceCurrentSelection() = runBlocking {
        val sessions = CodingSessions(app)
        val good = sessions.load().id!!
        val broken = sessions.create(null).id!!
        sessions.save(listOf(AgentMessage.user("will be corrupt")), interrupted = false)
        sessions.select(good)
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE active_events SET payload=? WHERE session_id=?", arrayOf("{broken", broken))
        }

        try { sessions.select(broken); throw AssertionError("Expected decode failure") }
        catch (_: SerializationException) { Unit }
        assertEquals(good, sessions.load().id)
    }

    @Test fun longSqliteProjectionKeepsTheCorrelatedReceiptOnRecovery() = runBlocking {
        val sessions = CodingSessions(app)
        val history = List(28) { AgentMessage.user("x".repeat(20_000)) }
        val call = AgentToolCall("pending", "write_file", "{}")
        val pending = history + AgentMessage.assistant("", listOf(call))

        sessions.save(pending, interrupted = true)

        val reopened = CodingSessions(app).load()
        assertEquals(pending, reopened.messages.dropLast(1))
        val receipt = reopened.messages.last().toolResults.single()
        assertEquals(call.id, receipt.callId)
        assertTrue(receipt.error)
    }

    @Test fun oversizedLegacySessionMigratesToSqlite() = runBlocking {
        val text = "x".repeat(512 * 1024)
        val original = Json.encodeToString(AgentMessage.serializer(), AgentMessage.user(text))
        app.chatData.edit { it[stringPreferencesKey("agent_messages")] = "[$original]" }
        val sessions = CodingSessions(app)
        assertEquals(text, sessions.load().messages.single().text)
        assertEquals(1, sessions.list().size)
    }

    @Test fun earlierSqliteSchemaUpgradesWithoutLosingEvents() = runBlocking {
        val id = "legacy-session"
        val original = AgentMessage.user("before schema upgrade")
        val db = app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null)
        db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, workspace_id TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("INSERT INTO sessions(id,title,created_at,updated_at,interrupted) VALUES(?,?,?,?,?)",
            arrayOf(id, "Legacy", 1L, 1L, 1))
        db.execSQL("INSERT INTO events(session_id,payload) VALUES(?,?)",
            arrayOf(id, Json.encodeToString(AgentMessage.serializer(), original)))
        db.execSQL("INSERT INTO metadata(key,value) VALUES('active_session',?)", arrayOf(id))
        db.execSQL("INSERT INTO metadata(key,value) VALUES('legacy_migrated','1')")
        db.version = 1
        db.close()

        val upgraded = CodingSessions(app)
        assertEquals(listOf(original), upgraded.load().messages)
        assertEquals(1, upgraded.fullEventCount(id))
        assertFalse(upgraded.list().single().pinned)
        upgraded.recordUsage(id, "after-upgrade", "provider", "model", AgentUsage(3, 2))
        assertEquals(1, CodingSessions(app).usage(id).reportedRequests)
        assertEquals(listOf(original), CodingSessions(app).load().messages)
        val selection = SessionModelSelection("route", "model")
        upgraded.setModelSelection(id, selection)
        assertEquals(selection, CodingSessions(app).load(id).modelSelection)
    }

    @Test fun versionFiveSessionsGainAnUnpinnedDefaultWithoutLosingHistory() = runBlocking {
        val id = "before-pinning"
        val message = AgentMessage.user("keep this conversation")
        val payload = Json.encodeToString(AgentMessage.serializer(), message)
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, workspace_id TEXT, " +
                "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0, " +
                "summary TEXT NOT NULL DEFAULT '', active_generation INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE active_events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE usage (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, " +
                "turn_id TEXT NOT NULL, provider_id TEXT NOT NULL, model TEXT NOT NULL, source TEXT NOT NULL, " +
                "context_input_tokens INTEGER, system_hash TEXT)")
            db.execSQL("CREATE TABLE compactions (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, " +
                "through_event_id INTEGER NOT NULL, summary TEXT NOT NULL, before_count INTEGER NOT NULL, " +
                "after_count INTEGER NOT NULL, created_at INTEGER NOT NULL, prefix_hash TEXT, active_hash TEXT, summary_hash TEXT)")
            db.execSQL("INSERT INTO sessions(id,title,created_at,updated_at) VALUES(?,?,?,?)",
                arrayOf(id, "Kept session", 1L, 1L))
            db.execSQL("INSERT INTO events(session_id,payload) VALUES(?,?)", arrayOf(id, payload))
            db.execSQL("INSERT INTO active_events(session_id,payload) VALUES(?,?)", arrayOf(id, payload))
            db.execSQL("INSERT INTO metadata(key,value) VALUES('active_session',?)", arrayOf(id))
            db.execSQL("INSERT INTO metadata(key,value) VALUES('legacy_migrated','1')")
            db.version = 5
        }

        val reopened = CodingSessions(app)

        assertEquals(listOf(message), reopened.load().messages)
        assertFalse(reopened.list().single().pinned)
        reopened.setPinned(id, true)
        assertTrue(CodingSessions(app).list().single().pinned)
    }

    @Test fun usageStaysWithSessionAndModelAfterRestart() = runBlocking {
        val sessions = CodingSessions(app)
        val first = sessions.load().id!!
        sessions.recordUsage(first, "turn-1", "anthropic", "claude", AgentUsage(100, 25, 40))
        sessions.recordUsage(first, "turn-1", "custom", "local", null)
        val second = sessions.create(null).id!!
        sessions.recordUsage(second, "turn-2", "gemini", "gemini", AgentUsage(60, 15))

        val reopened = CodingSessions(app)
        assertEquals(100L, reopened.usage(first).reportedInputTokens)
        assertEquals(25L, reopened.usage(first).reportedOutputTokens)
        assertEquals(1, reopened.usage(first).unknownRequests)
        assertEquals(60L, reopened.usage(second).reportedInputTokens)
    }

    @Test fun clearingCurrentSessionAlsoClearsUsageAndCompactionState() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("first"), AgentMessage.assistant("done"),
            AgentMessage.user("second"))
        sessions.save(history, interrupted = false)
        sessions.compact(history, history.takeLast(1), "older task")
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(10, 5))
        sessions.clear()

        val reopened = CodingSessions(app)
        assertTrue(reopened.load().messages.isEmpty())
        assertEquals("", reopened.load().summary)
        assertEquals(0, reopened.fullEventCount(id))
        assertEquals(0, reopened.usage(id).reportedRequests)
    }

    @Test fun repeatedCompactionKeepsFullHistoryBeyondOldDataStoreLimit() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        var active = emptyList<AgentMessage>()
        repeat(4) { index ->
            active += AgentMessage.user("request $index " + "x".repeat(180_000))
            active += AgentMessage.assistant("done $index")
            sessions.save(active, interrupted = false)
            val retained = listOf(AgentMessage.user("continue $index"))
            // Retained events must come from the original active transcript.
            active += retained.single()
            sessions.save(active, interrupted = false)
            active = sessions.compact(active, retained, "summary through $index")
        }
        val reopened = CodingSessions(app)
        val restored = reopened.load()
        assertEquals(listOf(AgentMessage.user("continue 3")), restored.messages.filter { it.role != com.kaiser.rivet.agent.AgentRole.Context })
        assertEquals(1, restored.messages.count { it.internalContext?.kind == "summary" })
        assertEquals("summary through 3", restored.summary)
        assertEquals(12, reopened.fullEventCount(id))
        assertTrue(reopened.recent(id, 100).sumOf { it.text.length } > 512 * 1024)
    }

    @Test fun failedCompactionLeavesActiveAndFullEventsUnchanged() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val original = listOf(AgentMessage.user("request"), AgentMessage.assistant("answer"))
        sessions.save(original, interrupted = false)
        try {
            sessions.compact(original, listOf(AgentMessage.user("invented")), "summary")
            throw AssertionError("Expected rejected active rewrite")
        } catch (_: IllegalArgumentException) { Unit }
        assertEquals(original, sessions.load().messages)
        assertEquals(2, sessions.fullEventCount(id))
    }

    @Test fun summaryOnlyReductionKeepsCanonicalAndActiveMessages() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val current = listOf(AgentMessage.user("Continue"))
        sessions.save(current, interrupted = false)

        val projected = sessions.compact(current, current, "Short task state")

        val reopened = CodingSessions(app)
        assertEquals(projected, reopened.load().messages)
        assertEquals(current, reopened.recent(id))
        assertEquals("Short task state", reopened.load().summary)
        assertEquals(1, reopened.fullEventCount(id))
    }

    @Test fun blankAssistantRetractionAfterCompactionKeepsCanonicalPrefix() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val original = listOf(AgentMessage.user("Original task"), AgentMessage.assistant("Done"),
            AgentMessage.user("Continue"))
        sessions.save(original, interrupted = false)
        val retained = sessions.compact(original, listOf(original.last()), "Prior work completed")
        sessions.save(retained + AgentMessage.assistant(""), interrupted = true)

        sessions.save(retained, interrupted = false)

        val reopened = CodingSessions(app)
        assertEquals(original, reopened.recent(id))
        assertEquals(3, reopened.fullEventCount(id))
        assertEquals(retained, reopened.load().messages)
        assertEquals("Prior work completed", reopened.load().summary)
    }

    @Test fun projectedToolPruningKeepsCanonicalHistoryAndValidatesStoredSummary() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("read", "read_file", "{\"path\":\"A.kt\"}")
        val original = listOf(
            AgentMessage.user("Inspect A"),
            AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult("read", "read_file",
                "{\"content\":\"${"x".repeat(22_000)}\"}", summary = "Read A.kt"))),
            AgentMessage.user("Continue the task"),
        )
        sessions.save(original, interrupted = false)
        val projected = AgentContext.pruneOldResults(original, protectedTailBytes = 1024)!!
        val stored = sessions.compact(original, projected, "Prior work was inspected")

        assertEquals(stored, CodingSessions(app).load().messages)
        assertEquals(original, CodingSessions(app).recent(id))
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE sessions SET summary='Unverified replacement' WHERE id=?", arrayOf(id))
        }
        val recovered = CodingSessions(app).load()
        assertEquals("", recovered.summary)
        assertTrue(recovered.messages.any { it.role == com.kaiser.rivet.agent.AgentRole.User &&
            it.text == "Continue the task" })
        assertEquals(original, CodingSessions(app).recent(id))
    }

    @Test fun changedCanonicalPrefixCannotReuseCompactionSummary() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val original = listOf(AgentMessage.user("Original task"), AgentMessage.assistant("Done"),
            AgentMessage.user("Continue"))
        sessions.save(original, interrupted = false)
        sessions.compact(original, listOf(original.last()), "Original task was done")
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE events SET payload=? WHERE id=(SELECT MIN(id) FROM events WHERE session_id=?)",
                arrayOf(Json.encodeToString(AgentMessage.serializer(), AgentMessage.user("Changed canonical task")), id))
        }

        val restored = CodingSessions(app).load()
        assertEquals("", restored.summary)
        assertEquals("Changed canonical task", CodingSessions(app).recent(id).first().text)
        assertTrue(restored.messages.any { it.text == "Continue" })
    }

    @Test fun versionFourCompactionMigratesOnceWithoutLosingHistoryOrUsage() = runBlocking {
        val id = "v4-session"
        val events = listOf(AgentMessage.user("Original objective"), AgentMessage.assistant("Investigated"),
            AgentMessage.user("Continue"))
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, workspace_id TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0, summary TEXT NOT NULL DEFAULT '', active_generation INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE active_events (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE compactions (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, through_event_id INTEGER NOT NULL, summary TEXT NOT NULL, before_count INTEGER NOT NULL, after_count INTEGER NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE usage (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, turn_id TEXT NOT NULL, provider_id TEXT NOT NULL, model TEXT NOT NULL, source TEXT NOT NULL, input_tokens INTEGER, output_tokens INTEGER, cache_read_tokens INTEGER, reasoning_tokens INTEGER, total_tokens INTEGER, created_at INTEGER NOT NULL, base_count INTEGER NOT NULL DEFAULT 0, base_last_hash TEXT, system_hash TEXT, active_generation INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT INTO sessions(id,title,workspace_id,created_at,updated_at,summary,active_generation) VALUES(?,?,?,?,?,?,?)",
                arrayOf(id, "Previous work", "content://v4/project", 1L, 1L, "Original objective remains", 1))
            events.forEach { message -> db.execSQL("INSERT INTO events(session_id,payload) VALUES(?,?)",
                arrayOf(id, Json.encodeToString(AgentMessage.serializer(), message))) }
            db.execSQL("INSERT INTO active_events(session_id,payload) VALUES(?,?)",
                arrayOf(id, Json.encodeToString(AgentMessage.serializer(), events.last())))
            db.execSQL("INSERT INTO compactions(session_id,through_event_id,summary,before_count,after_count,created_at) VALUES(?,?,?,?,?,?)",
                arrayOf(id, 3L, "Original objective remains", 3, 1, 1L))
            db.execSQL("INSERT INTO usage(session_id,turn_id,provider_id,model,source,input_tokens,output_tokens,created_at) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf(id, "turn", "provider", "model", "reported", 100, 10, 1L))
            db.execSQL("INSERT INTO metadata(key,value) VALUES('active_session',?)", arrayOf(id))
            db.execSQL("INSERT INTO metadata(key,value) VALUES('legacy_migrated','1')")
            db.version = 4
        }

        repeat(2) {
            val sessions = CodingSessions(app).apply { maxEventsPerSession = 1 }
            assertEquals(events.last(), sessions.load().messages.single())
            assertEquals("Original objective remains", sessions.load().summary)
            assertEquals(events, sessions.recent(id))
            assertEquals(1, sessions.usage(id).reportedRequests)
        }
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT prefix_hash,active_hash,summary_hash FROM compactions", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue((0..2).all { !cursor.isNull(it) })
            }
        }
    }

    @Test fun usageAnchorPricesOnlyNewDeltaAndInvalidatesOnCompactionOrModelSwitch() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        var active = listOf(AgentMessage.user("initial request"))
        sessions.save(active, interrupted = true)
        sessions.recordUsage(id, "turn", "provider-a", "model-a", AgentUsage(100, 25), active, "system")
        assertEquals(ContextEstimate(100, "reported"),
            sessions.contextEstimate(id, "provider-a", "model-a", active, "system"))
        active = active + AgentMessage.assistant("answer") + AgentMessage.user("more " + "x".repeat(400))
        sessions.save(active, interrupted = false)
        val delta = sessions.contextEstimate(id, "provider-a", "model-a", active, "system")
        assertEquals("estimated", delta.source)
        assertTrue(delta.tokens!! > 100)
        assertEquals("estimated", sessions.contextEstimate(id, "provider-a", "model-b", active, "system").source)

        val retained = listOf(active.last())
        sessions.compact(active, retained, "short summary")
        assertEquals("estimated", sessions.contextEstimate(id, "provider-a", "model-a", retained, "system").source)
    }

    @Test fun exactRequestAnchorIncludesToolsEndpointAndAnthropicCachedInput() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val messages = listOf(AgentMessage.user("Project instructions and task"))
        val tools = listOf(AgentToolDefinition("read_file", "Read a bounded chunk",
            buildJsonObject { put("type", "object") }))
        sessions.save(messages, interrupted = true)
        sessions.recordUsage(id, "turn", "anthropic", "claude", AgentUsage(20, 5, 70,
            cacheCreationTokens = 30), messages, "system", tools = tools,
            endpoint = "https://api.anthropic.com", providerType = ProviderType.Anthropic)

        val reopened = CodingSessions(app)
        assertEquals(ContextEstimate(120, "reported"), reopened.contextEstimate(id, "anthropic",
            "claude", messages, "system", tools = tools, endpoint = "https://api.anthropic.com"))
        assertEquals(20L, reopened.usage(id).reportedInputTokens)
        assertEquals("estimated", reopened.contextEstimate(id, "anthropic", "claude",
            listOf(AgentMessage.user("Changed project instructions")), "system", tools = tools,
            endpoint = "https://api.anthropic.com").source)
        assertEquals("estimated", reopened.contextEstimate(id, "anthropic", "claude", messages,
            "system", tools = emptyList(), endpoint = "https://api.anthropic.com").source)
        assertEquals("estimated", reopened.contextEstimate(id, "anthropic", "claude", messages,
            "system", tools = tools, endpoint = "https://other.example").source)
    }

    @Test fun outputOnlyUsageCannotBecomeTrustedInputAnchor() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val messages = listOf(AgentMessage.user("Question"))
        sessions.save(messages, interrupted = true)
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(outputTokens = 10), messages,
            "system")
        assertEquals(1, sessions.usage(id).unknownRequests)
        assertEquals("estimated", sessions.contextEstimate(id, "provider", "model", messages,
            "system").source)
    }

    @Test fun compactionRequestUsageDoesNotShadowNormalRequestAnchor() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val messages = listOf(AgentMessage.user("Continue the task"))
        sessions.save(messages, interrupted = true)
        sessions.recordUsage(id, "turn", "provider", "model", AgentUsage(500, 20), messages,
            "normal system")
        sessions.recordUsage(id, "compaction-turn", "provider", "model", AgentUsage(40, 10),
            listOf(AgentMessage.user("Older history")), "summary system")

        assertEquals(ContextEstimate(500, "reported"), sessions.contextEstimate(id, "provider",
            "model", messages, "normal system"))
        assertEquals(2, sessions.usage(id).reportedRequests)
    }

    @Test fun boundedLocalCompactionAttemptsKeepReasonBoundaryAndFailure() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("Original task"), AgentMessage.assistant("Done"),
            AgentMessage.user("Continue"))
        sessions.save(history, interrupted = false)
        val compacted = sessions.compact(history, listOf(history.last()), "task state",
            ContextAttempt("automatic", "estimated", 12_000, 4_000, "provider", "model"))
        sessions.recordContextFailure(id,
            ContextAttempt("overflow", "reported", 20_000, null, "provider", "model",
                failure = "context_summary_invalid"))
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT reason,estimate_source,through_event_id,outcome,failure_code " +
                "FROM context_attempts WHERE session_id=? ORDER BY id", arrayOf(id)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("automatic", cursor.getString(0))
                assertEquals("estimated", cursor.getString(1))
                assertTrue(cursor.getLong(2) > 0)
                assertEquals("compacted", cursor.getString(3))
                assertTrue(cursor.moveToNext())
                assertEquals("overflow", cursor.getString(0))
                assertEquals("reported", cursor.getString(1))
                assertEquals("failed", cursor.getString(3))
                assertEquals("context_summary_invalid", cursor.getString(4))
                assertFalse(cursor.moveToNext())
            }
        }
        assertEquals(compacted, CodingSessions(app).load().messages)
        assertEquals(history + InternalContext.compactionNotice(null, 4_000), sessions.recent(id))
        repeat(65) { index ->
            sessions.recordContextFailure(id, ContextAttempt("overflow", "estimated", index.toLong(),
                null, "provider", "model", failure = "context_headroom_unavailable"))
        }
        app.openOrCreateDatabase("coding-sessions.db", Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM context_attempts WHERE session_id=?", arrayOf(id)).use {
                it.moveToFirst()
                assertEquals(64, it.getInt(0))
            }
        }
    }

    @Test fun committedCompactionIsVisibleAfterReopenBeforeAnyOtherSave() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("Original task"), AgentMessage.assistant("Done"),
            AgentMessage.user("Continue"))
        sessions.save(history, interrupted = true)
        val projected = sessions.compact(history, listOf(history.last()), "task state",
            ContextAttempt("storage_pressure", "estimated", 12_000, 4_000, "provider", "model"))

        val reopened = CodingSessions(app)
        assertEquals(projected, reopened.load().messages)
        assertEquals(history + InternalContext.compactionNotice(null, 4_000), reopened.recent(id))
    }

    @Test fun explicitWritesStayWithTheirConversationAfterSelectionChanges() = runBlocking {
        val sessions = CodingSessions(app)
        val first = sessions.load().id!!
        val history = listOf(AgentMessage.user("Same task"), AgentMessage.assistant("Done"))
        sessions.save(history, interrupted = false)
        val second = sessions.create(null).id!!
        sessions.save(history, interrupted = false)

        val compacted = sessions.compact(history, listOf(history.last()), "First summary",
            expectedSessionId = first)
        val pending = compacted + AgentMessage.user("Follow up")
        sessions.save(pending, interrupted = false, expectedSessionId = first)
        sessions.markInterrupted(true, expectedSessionId = first)

        assertEquals(second, sessions.load().id)
        assertEquals(history, sessions.load().messages)
        assertEquals("", sessions.load().summary)
        assertFalse(sessions.load().interrupted)
        val background = sessions.select(first)
        assertEquals(pending, background.messages)
        assertEquals("First summary", background.summary)
        assertTrue(background.interrupted)
    }

    @Test fun staleCompactionFromAnotherStoreCannotDropNewlySavedEvent() = runBlocking {
        val first = CodingSessions(app)
        val id = first.load().id!!
        val original = listOf(AgentMessage.user("Inspect"), AgentMessage.assistant("Done"))
        first.save(original, interrupted = false)
        val second = CodingSessions(app)
        assertEquals(original, second.load().messages)
        val newer = original + AgentMessage.user("New instruction")
        second.save(newer, interrupted = false)

        try {
            first.compact(original, listOf(original.last()), "stale task", expectedSessionId = id)
            throw AssertionError("Expected stale compaction rejection")
        } catch (_: IllegalStateException) { Unit }

        assertEquals(newer, CodingSessions(app).load().messages)
        assertEquals(newer, first.recent(id))
        assertEquals("", first.load().summary)
    }

    @Test fun turnInProgressMarkerSurvivesBeforeFirstAssistantReplyAndClearsOnCompletion() = runBlocking {
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val prompt = listOf(AgentMessage.user("Fix the crash"))
        sessions.save(prompt, interrupted = true)

        val restoredAfterDeath = CodingSessions(app).load()
        assertTrue(restoredAfterDeath.interrupted)
        assertEquals(prompt, restoredAfterDeath.messages)
        assertTrue(CodingSessions(app).select(id).interrupted)
        assertTrue(CodingSessions(app).list().single { it.id == id }.interrupted)

        val completed = prompt + AgentMessage.assistant("Fixed the crash.")
        sessions.save(completed, interrupted = false)
        val afterCompletion = CodingSessions(app).load()
        assertFalse(afterCompletion.interrupted)
        assertEquals(completed, afterCompletion.messages)
        assertFalse(CodingSessions(app).list().single { it.id == id }.interrupted)
    }
}

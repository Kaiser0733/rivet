package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.GoalContext
import com.kaiser.rivet.agent.GoalDocument
import com.kaiser.rivet.agent.GoalState
import com.kaiser.rivet.agent.TaskCheckpoint
import com.kaiser.rivet.agent.ProjectContext
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.withManualContextWindow
import com.kaiser.rivet.provider.withManualMaxOutputTokens
import com.kaiser.rivet.storage.ContextAttempt
import com.kaiser.rivet.storage.ContextEstimate
import com.kaiser.rivet.storage.ContextStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCheckpointTest {
    @Test fun aSingleCompletedTurnCompactsTheActualSmallWindowRequest() = runBlocking {
        val endpoint = "https://example.invalid"
        val provider = SummaryProvider("""{"STATE":["Investigated the workspace."]}""")
        val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "Test", endpoint, "small",
            modelContextLimit = ModelContextLimit("small", endpoint, 16_000)).withManualMaxOutputTokens(2_000)
        val preparation = ContextPreparation(ProjectionStore(), "session", provider, config, "turn", "",
            useRequestEstimate = true) { messages, _ ->
            AgentRequest("small", modelMessages(messages), "S".repeat(30_500), ReasoningLevel.Default, emptyList())
        }
        val user = AgentMessage.user("Inspect the project")
        val messages = listOf(user, AgentMessage.assistant("investigation result ".repeat(420)))
        val before = preparation.footprint(messages)
        val compacted = preparation.prepare(messages, force = true, reason = "manual")
        val after = preparation.footprint(compacted)
        assertTrue("The model request went from $before to $after tokens", before - after > 2_000)
        assertTrue(user in compacted)
        assertEquals(compacted, preparation.prepare(compacted))
        assertEquals(1, provider.requests.size)
    }

    @Test fun userFactsSurviveModelRewritingAndTakePriorityInRecall() = runBlocking {
        val fact = "Keep the code word papaya-17 and the number 7777."
        val provider = SummaryProvider("""{"EXACT VALUES":["code word papaya number 7777 both"]}""")
        val preparation = preparation(provider)
        val history = listOf(AgentMessage.user(fact), AgentMessage.assistant("x".repeat(40_000)),
            AgentMessage.user("Continue the task"))
        val compacted = preparation.prepare(history)
        assertTrue(checkpoint(compacted).contains(fact))
        val wrong = com.kaiser.rivet.agent.ArchiveWindow("Checkpoint", 3, 0, "code word papaya and number 7777", emptyList())
        val original = com.kaiser.rivet.agent.ArchiveWindow("You", 1, 0, fact, emptyList())
        val recalled = com.kaiser.rivet.agent.ArchiveRecall.directAnswer(listOf(wrong, original), listOf("code word", "number"))
        assertTrue(recalled.endsWith(fact))
        assertFalse(recalled.contains(wrong.match))
    }

    @Test fun compactionUsesTheSameSchemaButOmitsEmptySectionsForCloudAndLocal() = runBlocking {
        val headings = listOf("GOAL", "DECISIONS + WHY", "CONSTRAINTS & PREFERENCES",
            "STATE", "OPEN THREADS", "EXACT VALUES")
        for (type in listOf(ProviderType.Gemini, ProviderType.Local)) {
            val provider = SummaryProvider("""{"OPEN THREADS":["Verify"]}""")
            val summary = checkpoint(preparation(provider, type).prepare(history("Fix the crash")))
            for (heading in headings) {
                assertEquals(heading == "GOAL" || heading == "OPEN THREADS", summary.contains("\n$heading\n"))
                assertTrue(provider.requests.single().system.contains("\"$heading\""))
            }
        }
    }

    @Test fun twoCompactionsKeepTheExactGoalBlock() = runBlocking {
        val goal = "  Fix \"src/A.kt\".\n  Keep spacing, café, and /tmp/Build A.\n"
        val provider = SummaryProvider("""{"GOAL":"Paraphrased"}""", """{"GOAL":"Different paraphrase"}""")
        val (first, second) = twoCompactions(provider, goal)
        val exactGoalBlock = "\nGOAL\n$goal\n"

        assertTrue(first.contains(exactGoalBlock))
        assertTrue(second.contains(exactGoalBlock))
        assertFalse(first.contains("Paraphrased"))
        assertFalse(second.contains("Different paraphrase"))
    }

    @Test fun secondCompactionKeepsPriorDecisionsAndArchivesSupersededOnes() = runBlocking {
        val provider = SummaryProvider(
            """{"DECISIONS + WHY":["Use SQLite because it is local","Use A because it is simpler"],"CONSTRAINTS & PREFERENCES":["Keep paths exact"]}""",
            """{"DECISIONS + WHY":["SUPERSEDED: Use A because it is simpler","Use B because A failed"]}""",
        )
        val (_, lastSummary) = twoCompactions(provider, "Fix the crash")

        assertTrue(lastSummary.contains("Use SQLite because it is local"))
        assertFalse(lastSummary.contains("Use A because it is simpler"))
        assertTrue(lastSummary.contains("Use B because A failed"))
        assertTrue(lastSummary.contains("Keep paths exact"))
        val secondInput = provider.requests[1].messages.single().text
        assertTrue(secondInput.contains("Previous checkpoint"))
        assertTrue(secondInput.contains("Use SQLite because it is local"))
        assertEquals(2, provider.requests.size)
    }

    private suspend fun twoCompactions(provider: SummaryProvider, goal: String): Pair<String, String> {
        val preparation = preparation(provider)
        val first = preparation.prepare(history(goal))
        val second = preparation.prepare(first + AgentMessage.assistant("y".repeat(40_000)) + AgentMessage.assistant("Done"))
        return checkpoint(first) to checkpoint(second)
    }

    private fun history(goal: String) =
        listOf(AgentMessage.user("Old transcript"), AgentMessage.assistant("x".repeat(40_000)), AgentMessage.user(goal))

    private fun checkpoint(messages: List<AgentMessage>): String =
        messages.single { it.internalContext?.kind == "summary" }.internalContext!!.modelText()

    @Test fun checkpointCapRemovesOldestStateBeforeProtectedSections() = runBlocking {
        val provider = SummaryProvider(
            """{"STATE":["Old detail ${"x".repeat(6100)}","Newest detail"],"DECISIONS + WHY":["Keep SQLite because it works"],"CONSTRAINTS & PREFERENCES":["Keep paths exact"],"EXACT VALUES":["src/A.kt"]}""",
        )
        val preparation = preparation(provider)
        val goal = AgentMessage.user("Fix the build")
        val history = listOf(AgentMessage.user("Inspect"), AgentMessage.assistant("x".repeat(40_000)), goal)

        val summary = preparation.prepare(history).first().internalContext!!.modelText()

        assertFalse(summary.contains("Old detail"))
        assertTrue(summary.contains("Newest detail"))
        assertTrue(summary.contains("Keep SQLite because it works"))
        assertTrue(summary.contains("Keep paths exact"))
        assertTrue(summary.contains("src/A.kt"))
    }

    @Test fun summarizerReceivesPrunedOriginalBodyEvenWhenPlanningUsesToolStubs() = runBlocking {
        val head = "H".repeat(4096)
        val tail = "T".repeat(1024)
        val call = AgentToolCall("read", "read_file", "{}")
        val first = AgentMessage.user("Inspect")
        val history = listOf(
            first, AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, head + "M".repeat(5000) + tail))),
            AgentMessage.assistant("A".repeat(40_000)), AgentMessage.user("Continue the fix"),
        )
        val provider = SummaryProvider("""{"EXACT VALUES":["src/A.kt"]}""")

        val reduced = preparation(provider).prepare(history)

        assertFalse(first in reduced)
        val input = provider.requests.single().messages.single().text
        assertTrue(input.contains(head + "\n[Tool result middle omitted.]\n" + tail))
        assertFalse(input.contains("M".repeat(100)))
    }

    private fun largeManual(store: ProjectionStore, provider: ProviderClient,
                            redactions: List<String> = emptyList()): ContextPreparation {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid", "large").withManualContextWindow(1_050_000)
        return ContextPreparation(store, "session", provider, config, "turn", "",
            useRequestEstimate = true, redactions = redactions) { messages, _ ->
            AgentRequest("large", modelMessages(messages), "S".repeat(18_000), ReasoningLevel.Default, emptyList())
        }
    }

    @Test fun maskedTargetsCannotLeakAtEitherPreviewBoundaryAndPartialGroupsDoNotAuthorizeTrim() = runBlocking {
        val secret = "opaqueVALUE-test-only"
        val calls = (0 until 24).map { i ->
            val path = "p".repeat(if (i == 0) 1192 else 152) + secret
            AgentToolCall("read$i", "read_file", """{"path":"$path"}""")
        }
        val history = buildList {
            add(AgentMessage.user("Inspect these"))
            add(AgentMessage.assistant("", calls))
            add(AgentMessage.tools(calls.map { AgentToolResult(it.id, it.name,
                "not found " + "x".repeat(11_000), error = true) }))
            repeat(16) { add(AgentMessage.assistant("Finding $it " + "y".repeat(18_000))) }
            add(AgentMessage.user("Continue"))
            add(AgentMessage.assistant("Done"))
        }
        val provider = SummaryProvider("""{"STATE":["Reviewed"]}""")
        val store = ProjectionStore()
        val prep = largeManual(store, provider, listOf(secret))
        prep.prepare(history, force = true, reason = "manual")
        val text = provider.requests.single().messages.single().text
        assertFalse("registered values must be masked before clipping", "opaque" in text)
        assertTrue("each result status must reach the helper", text.lineSequence()
            .count { it.startsWith("TOOL RESULT: read_file error") } == calls.size)
        assertFalse("a body omitted from a digest must remain in the archive", store.covered)
        assertTrue(TaskCheckpoint.previous(prep.summary).omitted)
    }

    @Test fun multilingualDigestKeepsCurrentMemoryAndTheNextRequestPrefix() = runBlocking {
        val secret = "opaqueVALUE-test-only"
        val path = "p".repeat(152) + secret
        val rows = buildList {
            addAll(GoalContext.updates(emptyList(), "project", GoalDocument(text = "old-memory", state = GoalState.Active, setOn = "2026-12-01")))
            add(AgentMessage.user("Keep all file names intact."))
            add(AgentMessage.assistant("", listOf(AgentToolCall("read", "read_file", """{"path":"$path"}"""))))
            add(AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "blocked", error = true))))
            repeat(180) { i -> add(AgentMessage.assistant("row-$i " + "हिंदी📝".repeat(400) + " end-$i")) }
            addAll(GoalContext.updates(emptyList(), "project", GoalDocument(text = "current-memory", state = GoalState.Active, setOn = "2026-12-01")))
            add(AgentMessage.user("Continue"))
            add(AgentMessage.assistant("Reviewed"))
        }
        val provider = SummaryProvider(*Array(10) { """{"STATE":["Reviewed"]}""" })
        val store = ProjectionStore()
        val prep = largeManual(store, provider, listOf(secret))
        val before = prep.requestFor(rows)
        val active = prep.prepare(rows, force = true, reason = "manual")
        val after = prep.requestFor(active)
        val next = prep.requestFor(active + AgentMessage.user("Next"))
        assertEquals(before.system, after.system)
        assertEquals(after.messages, next.messages.dropLast(1))
        assertEquals(1, after.messages.count { "current-memory" in it.text })
        assertFalse(after.messages.any { "old-memory" in it.text })
        assertEquals(1, provider.requests.size)
        val digest = provider.requests.single().messages.single().text
        assertTrue(digest.toByteArray().size <= 96 * 1024)
        assertEquals(digest, digest.toByteArray().decodeToString())
        assertTrue("row-0 " in digest && " end-0" in digest && "blocked" in digest)
        assertFalse("opaque" in digest)
        assertFalse(store.covered)
    }

    @Test fun cancellationDuringTheLastHelperCannotCommitItsReply() = runBlocking {
        val history = listOf(AgentMessage.user("Inspect"), AgentMessage.assistant("x".repeat(450_000)),
            AgentMessage.user("Continue"))
        val provider = SummaryProvider("""{"STATE":["Reviewed"]}""").apply { cancelOnReply = true }
        val store = ProjectionStore()
        val prep = largeManual(store, provider)
        val job = launch { prep.prepare(history, force = true, reason = "manual") }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, provider.requests.size)
        assertFalse(store.committed)
        assertTrue(prep.summary.isEmpty())
    }

    @Test fun largeLastToolResultIsPartOfTheFloorNotAnExcuseToLeaveAllHistory() = runBlocking {
        val history = buildList {
            repeat(45) { add(AgentMessage.assistant("Finding $it " + "x".repeat(11_000))) }
            add(AgentMessage.user("Read the complete file"))
            add(AgentMessage.assistant("", listOf(AgentToolCall("read", "read_file", "{}"))))
            add(AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "x".repeat(260_000)))))
        }
        val provider = SummaryProvider("""{"STATE":["Reviewed"]}""")
        val prep = largeManual(ProjectionStore(), provider)
        val next = prep.prepare(history, force = true, reason = "manual")
        assertTrue(next.takeLast(3) == history.takeLast(3))
        assertTrue("the old work still has room to shrink", prep.footprint(next) in 80_001L..100_000L)
    }

    @Test fun aTrailingMemorySnapshotDoesNotMakeTheNewestToolPairDisposable() = runBlocking {
        val rows = buildList {
            repeat(45) { add(AgentMessage.assistant("Finding $it " + "x".repeat(11_000))) }
            add(AgentMessage.user("Read the complete file"))
            add(AgentMessage.assistant("", listOf(AgentToolCall("read", "read_file", "{}"))))
            add(AgentMessage.tools(listOf(AgentToolResult("read", "read_file", "x".repeat(260_000)))))
        }
        val history = rows + GoalContext.updates(rows, "project", GoalDocument(text = "current-memory", state = GoalState.Active, setOn = "2026-12-01"))
        val provider = SummaryProvider("""{"STATE":["Reviewed"]}""")
        val prep = largeManual(ProjectionStore(), provider)
        val next = prep.prepare(history, force = true, reason = "manual")
        assertTrue("logical last tool result was stubbed", next.takeLast(3) == rows.takeLast(3))
        assertTrue(prep.requestFor(next).messages.any { "current-memory" in it.text })
        assertTrue(prep.footprint(next) in 80_001L..100_000L)
    }

    private fun preparation(provider: ProviderClient, type: ProviderType = ProviderType.Gemini): ContextPreparation {
        val endpoint = "https://example.invalid"
        val base = ProviderConfig("test", type, "Test", endpoint, "small",
            modelContextLimit = ModelContextLimit("small", endpoint, 8192))
        val config = if (type == ProviderType.Local) base.withManualMaxOutputTokens(2048) else base
        return ContextPreparation(ProjectionStore(), "session", provider, config, "turn", "") { messages, _ ->
            AgentRequest("small", modelMessages(messages), "S".repeat(6000), ReasoningLevel.Default, emptyList())
        }
    }

    private class ProjectionStore : ContextStore {
        var committed = false
        var covered = false
        override suspend fun compact(expected: List<AgentMessage>, retained: List<AgentMessage>, summary: String,
                                     attempt: ContextAttempt?, expectedSessionId: String?, summaryCoversRemoved: Boolean): List<AgentMessage> {
            committed = true
            covered = summaryCoversRemoved
            return ProjectContext.projection(expected, retained, summary)
        }

        override suspend fun recordContextFailure(sessionId: String, attempt: ContextAttempt) = Unit

        override suspend fun recordUsage(sessionId: String, turnId: String, providerId: String, model: String,
                                         usage: AgentUsage?, requestMessages: List<AgentMessage>, system: String,
                                         tools: List<AgentToolDefinition>, endpoint: String, providerType: ProviderType?,
                                         reasoning: ReasoningLevel) = Unit

        override suspend fun contextEstimate(sessionId: String, providerId: String, model: String,
                                             messages: List<AgentMessage>, system: String, tools: List<AgentToolDefinition>,
                                             endpoint: String, reasoning: ReasoningLevel): ContextEstimate =
            ContextEstimate(ContextBudget.estimateRequestTokens(AgentRequest(model, messages, system, reasoning, tools)),
                "estimated")
    }

    private class SummaryProvider(vararg responses: String) : ProviderClient {
        private val responses = responses.toList()
        val requests = mutableListOf<AgentRequest>()
        var cancelOnReply = false

        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "ok")

        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            requests += request
            val text = if (request.system.contains("\"GOAL\"")) responses[requests.lastIndex]
                else """{"objective":"Paraphrased task","decisions":["Use B because A failed"]}"""
            onDelta(text)
            if (cancelOnReply) currentCoroutineContext().cancel()
            return AgentResponse(text = text)
        }
    }
}

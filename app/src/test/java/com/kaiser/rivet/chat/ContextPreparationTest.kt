package com.kaiser.rivet.chat

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.TaskState
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.withManualContextWindow
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.ContextAttempt
import com.kaiser.rivet.storage.ContextEstimate
import com.kaiser.rivet.storage.ContextStore
import com.kaiser.rivet.subagent.ResultEnvelope
import com.kaiser.rivet.subagent.WorkerClaim
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ContextPreparationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val endpoint = "https://example.invalid"

    @Test fun verifiedSmallWindowsKeepTheLatestRequestForTheProvider() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val latest = listOf(AgentMessage.user("Hi"))
        val limits = listOf(1, 2, 100, 1024, 2048, 2049, 4096, 8192, 16384)

        for (limit in limits) {
            sessions.clear()
            sessions.save(latest, interrupted = true)
            val provider = SummaryProvider()
            val preparation = preparation(sessions, id, limit, provider)
            try {
                assertEquals(latest, preparation.prepare(latest))
            } catch (_: com.kaiser.rivet.provider.ProviderError.ContextUnfit) {
                // A clean refusal is also acceptable; silent truncation is not.
            }
            assertEquals(0, provider.requests.size)
            assertEquals(latest, sessions.recent(id))
            assertEquals(1, sessions.fullEventCount(id))
        }
    }

    @Test fun smallUsableWindowReducesOldGroupsAndRetainsLatestRequest() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("Old investigation " + "x".repeat(12_000)),
            AgentMessage.assistant("Found a clue"), AgentMessage.user("Continue the current fix"))
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 4096, provider)

        val retained = preparation.prepare(history)

        assertTrue(retained.contains(history.last()))
        assertTrue(retained.count { it.internalContext == null } < history.size)
        assertEquals(history, sessions.recent(id).filter { it.internalContext == null })
        assertEquals(1, provider.requests.size)
        assertTrue(preparation.summary.contains("Continue"))
    }

    @Test fun latestUserTooLargeForTheSmallestProjectionStopsCleanly() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val latest = listOf(AgentMessage.user("x".repeat(40_000)))
        sessions.save(latest, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 4096, provider)

        try {
            preparation.prepare(latest)
            error("Expected the request to be refused, not silently truncated")
        } catch (expected: com.kaiser.rivet.provider.ProviderError.ContextUnfit) {
            assertEquals("small", expected.model)
        }

        assertEquals(0, provider.requests.size)
        assertEquals(latest, sessions.load().messages)
        assertEquals(latest, sessions.recent(id))
    }

    @Test fun smallerModelCanShortenPriorTaskStateWithoutDroppingCurrentUser() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val latest = listOf(AgentMessage.user("Continue the fix"))
        sessions.save(latest, interrupted = true)
        val prior = TaskState("Original objective", completed = List(9) { "x".repeat(800) },
            nextStep = "Continue the fix").encode()
        val active = sessions.compact(latest, latest, prior)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 4096, provider, prior)

        val reduced = preparation.prepare(active)
        assertEquals(latest, reduced.filter { it.internalContext == null })
        assertEquals(1, reduced.count { it.internalContext?.kind == "summary" })

        assertTrue(provider.requests.isEmpty())
        assertEquals(latest, sessions.recent(id).filter { it.internalContext == null })
        assertTrue(sessions.load().summary.contains("Continue the fix"))
    }

    @Test fun summaryRequestKeepsNewestRemovedGroupUnderTightInputBudget() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = (0 until 70).map { index ->
            AgentMessage.user(if (index == 69) "Continue" else "marker-$index " + "x".repeat(3000))
        }
        sessions.save(history, interrupted = true)
        val prior = TaskState("Carry original objective", completed = List(9) { "y".repeat(800) },
            nextStep = "Check the latest boundary").encode()
        val active = sessions.compact(history, history, prior)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 16384, provider, prior)

        val retained = preparation.prepare(active)

        val newestRemoved = history.last { it !in retained }.text.substringBefore(' ')
        val inputs = provider.requests.map { it.messages.single().text }
        assertTrue(inputs.any { it.contains(newestRemoved) })
        assertTrue(inputs.any { it.contains("Check the latest boundary") })
        assertFalse(inputs.any { it.contains("Earlier removed events omitted") })
        assertEquals(history, sessions.recent(id).filter { it.internalContext == null })
    }

    @Test fun longChatCompactsWithAnOversizedWorkerResultInItsNewestGroup() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val call = AgentToolCall("wait", "await_subagents", "{}")
        val envelope = ResultEnvelope.build("worker-1", RunPhase.Done,
            WorkerClaim("long.txt begins here\n" + "λ".repeat(30_000)))
        val originalResult = """{"workers":[$envelope]}"""
        val history = (1..32).flatMap { index ->
            listOf(AgentMessage.user("Check $index"), AgentMessage.assistant("Checked $index"))
        } + listOf(AgentMessage.user("What did the worker find?"), AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, originalResult))))
        sessions.save(history, interrupted = true)
        val preparation = preparation(sessions, id, 16384, SummaryProvider())

        val retained = preparation.prepare(history, force = true)

        val result = retained.last().toolResults.single()
        assertEquals(call.id, result.callId)
        assertTrue(result.content.toByteArray().size <= ResultEnvelope.MAX_PUSH_BYTES)
        assertTrue(result.content.contains("long.txt begins here"))
        assertTrue(result.content.contains("worker-1"))
        assertTrue(preparation.footprint(retained) < preparation.footprint(history))
        assertEquals(retained, sessions.load().messages)
        assertEquals(history, sessions.recent(id).filter { it.internalContext == null })
    }

    @Test fun transcriptWithRepeatedLargeFileCreateAndReadBacksStubsInsteadOfDying() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val largeHtml = "<html><body>" + "<div class=\"card\">dashboard</div>".repeat(1200) + "</body></html>"
        val transcript = buildList {
            add(AgentMessage.user("Build a single-file dashboard in index.html"))
            val createCall = com.kaiser.rivet.agent.AgentToolCall(
                "call-write-1",
                "write_file",
                """{"path":"index.html","content":"$largeHtml"}""",
            )
            add(AgentMessage.assistant("", listOf(createCall)))
            add(AgentMessage.tools(listOf(com.kaiser.rivet.agent.AgentToolResult(
                "call-write-1",
                "write_file",
                """{"path":"index.html","size":${largeHtml.length},"sha256":"sha-1"}""",
                summary = "Wrote index.html",
            ))))
            repeat(5) { step ->
                val callId = "call-read-$step"
                add(AgentMessage.assistant("", listOf(com.kaiser.rivet.agent.AgentToolCall(
                    callId,
                    "read_file",
                    """{"path":"index.html","offset":${step * 8000},"limit":24000}""",
                ))))
                add(AgentMessage.tools(listOf(com.kaiser.rivet.agent.AgentToolResult(
                    callId,
                    "read_file",
                    """{"path":"index.html","size":${largeHtml.length},"sha256":"sha-1","content":"$largeHtml"}""",
                    summary = "Read index.html chunk $step",
                ))))
            }
        }
        sessions.save(transcript, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 16_000, provider)

        val reduced = preparation.prepare(transcript)

        assertEquals(0, provider.requests.size)
        assertTrue(com.kaiser.rivet.agent.AgentContext.serializedBytes(reduced) < 12_000)
        assertTrue(reduced.flatMap { it.toolCalls }.any { it.arguments.contains("\"arguments_pruned\":true") })
        assertTrue(reduced.flatMap { it.toolResults }.any { it.content.contains("\"output_pruned\":true") })
        assertTrue(reduced.flatMap { it.toolResults }.any { it.content.contains("\"path\":\"index.html\"") })
    }

    // Compaction must happen while there is still room to send the compacted request, so
    // the same turn continues; waiting for the ceiling is what dead-stopped long chats.
    @Test fun aConversationOverTheTriggerCompactsWellBeforeTheCeiling() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("Old investigation " + "x".repeat(84_000)),
            AgentMessage.assistant("Found a clue"), AgentMessage.user("Continue the current fix"))
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 32_768, provider)

        val retained = preparation.prepare(history)

        assertTrue("the request must shrink", retained.count { it.internalContext == null } < history.size)
        assertTrue("the newest request survives verbatim", retained.contains(history.last()))
        assertTrue("a summary replaces the old history", preparation.summary.isNotBlank())
        assertEquals("one summary call is enough", 1, provider.requests.size)
    }

    @Test fun anUnknownLargeModelIsNotCompactedAtOneHundredThousandTokens() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = listOf(AgentMessage.user("Old task " + "x".repeat(300_000)),
            AgentMessage.assistant("Done"), AgentMessage.user("Continue"))
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "Custom",
            endpoint, "step-5-preview")
        val preparation = ContextPreparation(sessions, id, provider, config, "turn-unknown", "") { messages, _ ->
            AgentRequest("step-5-preview", com.kaiser.rivet.agent.modelMessages(messages),
                "System", ReasoningLevel.Default, emptyList())
        }

        val retained = preparation.prepare(history)

        assertEquals("an unknown window is sent as-is", history, retained)
        assertEquals("no proactive summary", 0, provider.requests.size)
        assertEquals(history, sessions.recent(id))
    }

    @Test fun aFormerByteThresholdDoesNotCompactAKnownLargeWindow() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        // ~600 KB / ~200K tokens: past the old 448 KB projection trigger, far under
        // the real 1M token window.
        val history = listOf(AgentMessage.user("Old dump " + "x".repeat(600_000)),
            AgentMessage.assistant("Noted"), AgentMessage.user("Continue the fix"))
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val config = ProviderConfig("test", ProviderType.OpenAiCompatible, "Test", endpoint, "big")
            .withManualContextWindow(1_000_000)
        val preparation = ContextPreparation(sessions, id, provider, config, "turn-big", "") { messages, _ ->
            AgentRequest("big", com.kaiser.rivet.agent.modelMessages(messages),
                "S".repeat(6000), ReasoningLevel.Default, emptyList())
        }

        val retained = preparation.prepare(history)

        assertEquals("a known large window is not byte-compacted", history, retained)
        assertEquals("no summary request is paid for", 0, provider.requests.size)
        assertEquals(history, sessions.recent(id))
    }

    @Test fun aRequestTooLargeForTheSmallestProjectionStopsBeforeProvider() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val huge = listOf(AgentMessage.user("Pasted dump " + "x".repeat(60_000)))
        sessions.save(huge, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 16_000, provider)

        var failure: Throwable? = null
        try {
            preparation.prepare(huge)
        } catch (error: Throwable) {
            failure = error
        }
        assertTrue("the user gets a clear choice instead of a dead request",
            failure is com.kaiser.rivet.provider.ProviderError.ContextUnfit)
        assertEquals("the transcript is kept untouched", huge, sessions.recent(id))
        assertEquals("no provider request is made", 0, provider.requests.size)
    }

    @Test fun aMultiChunkSwitchDownKeepsTheStatedConstraintVerbatim() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val constraint = "EXACT-LIMIT-42 must stay unchanged"
        val history = buildList {
            add(AgentMessage.user(constraint))
            repeat(80) { index ->
                add(AgentMessage.user("Investigate area $index " + "x".repeat(2_000)))
                add(AgentMessage.assistant("Finding $index " + "y".repeat(2_000)))
            }
            add(AgentMessage.user("Continue the current fix"))
        }
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 32_768, provider)

        val retained = preparation.prepare(history)

        assertTrue("a large removed history must be summarised in chunks; sizes=${provider.requests.map { it.messages.single().text.length }}", provider.requests.size > 1)
        assertTrue("every removed chunk is offered to the summariser",
            provider.requests.any { request -> request.messages.single().text.contains(constraint) })
        assertTrue("the exact constraint survives in the checkpoint", preparation.summary.contains(constraint))
        assertEquals("Continue the current fix", retained.last().text)
    }

    @Test fun switchingDownToAWindowThatCannotHoldTheNewestRequestFailsCleanly() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        val history = buildList {
            repeat(8) { index ->
                add(AgentMessage.user("Inspect $index " + "x".repeat(4_000)))
                add(AgentMessage.assistant("Analysis $index " + "y".repeat(1_500)))
            }
            add(AgentMessage.user("Continue with the constraint " + "z".repeat(50_000)))
        }
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 16_000, provider)

        var failure: Throwable? = null
        try {
            preparation.prepare(history)
        } catch (error: Throwable) {
            failure = error
        }
        assertTrue(failure is com.kaiser.rivet.provider.ProviderError.ContextUnfit)
        assertEquals("the original transcript survives the failed switch", history, sessions.recent(id))
        assertEquals(0, provider.requests.size)
    }

    // A request that still fits the window must be sent even when there is nothing left to
    // compact: refusing it is a dead stop for a request the provider would have accepted.
    @Test fun aRequestThatStillFitsIsSentWhenNothingCanBeCompacted() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        // One long user message and nothing else: no tool pair to prune, and no room for
        // a summary, but the request is under the 16,000-token ceiling.
        val history = listOf(AgentMessage.user("Pasted notes " + "x".repeat(26_000)))
        sessions.save(history, interrupted = true)
        val provider = SummaryProvider()
        val preparation = preparation(sessions, id, 16_000, provider)

        val retained = preparation.prepare(history)

        assertEquals("nothing was compacted, so the request is unchanged", history, retained)
        assertEquals("no summary is worth paying for here", 0, provider.requests.size)
    }

    @Test fun aFailingSummariserKeepsTheSendableTranscript() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        // ~30 k estimated tokens against a 32 768 ceiling: over the compaction trigger, but
        // still inside the ceiling, so the request itself is sendable.
        val history = listOf(AgentMessage.user("Old investigation " + "x".repeat(84_000)),
            AgentMessage.assistant("Found a clue"), AgentMessage.user("Continue the current fix"))
        sessions.save(history, interrupted = true)
        val provider = FailingSummaryProvider()
        val preparation = preparation(sessions, id, 32_768, provider)

        assertEquals(history, preparation.prepare(history))
        assertTrue(provider.requests.isNotEmpty())
        assertEquals("nothing was committed", "", preparation.summary)
        assertEquals("the stored transcript is unchanged", history, sessions.recent(id))
    }

    // Kaiser's device case: a long chat whose compacted projection fit what the model would take,
    // refused anyway because the projection did not fit the comfortable margin Rivet aims for. A
    // request is sendable when it fits the ceiling and is smaller than what we would otherwise send,
    // and that is all — no third condition may creep back in, or the wall comes back with it.
    @Test fun aProjectionThatFitsTheCeilingIsSentEvenAboveTheComfortableTarget() {
        val ceiling = 220_000L
        assertTrue("fits the ceiling, just above the aim: this is the device dead end",
            projectionCanBeSent(ceiling - 1, baseline = ceiling + 40_000, ceiling = ceiling))
        assertFalse("at the ceiling is not sendable",
            projectionCanBeSent(ceiling, baseline = ceiling + 40_000, ceiling = ceiling))
        assertFalse("no smaller than the request it replaces is not progress",
            projectionCanBeSent(ceiling - 1, baseline = ceiling - 1, ceiling = ceiling))
    }

    @Test fun contextPreparationUsesContextStoreSeamWithoutCodingSessions() = runBlocking {
        var estimates = 0
        var compactions = 0
        val fakeStore = object : ContextStore {
            override suspend fun compact(
                expected: List<AgentMessage>,
                retained: List<AgentMessage>,
                summary: String,
                attempt: ContextAttempt?,
                expectedSessionId: String?,
                summaryCoversRemoved: Boolean,
            ): List<AgentMessage> {
                compactions++
                return retained
            }

            override suspend fun recordContextFailure(sessionId: String, attempt: ContextAttempt) = Unit

            override suspend fun recordUsage(
                sessionId: String,
                turnId: String,
                providerId: String,
                model: String,
                usage: com.kaiser.rivet.agent.AgentUsage?,
                requestMessages: List<AgentMessage>,
                system: String,
                tools: List<com.kaiser.rivet.agent.AgentToolDefinition>,
                endpoint: String,
                providerType: ProviderType?,
                reasoning: ReasoningLevel,
            ) = Unit

            override suspend fun contextEstimate(
                sessionId: String,
                providerId: String,
                model: String,
                messages: List<AgentMessage>,
                system: String,
                tools: List<com.kaiser.rivet.agent.AgentToolDefinition>,
                endpoint: String,
                reasoning: ReasoningLevel,
            ): ContextEstimate {
                estimates++
                return ContextEstimate(128L, "estimated")
            }
        }
        val config = ProviderConfig("test", ProviderType.Gemini, "Test", endpoint, "small",
            modelContextLimit = ModelContextLimit("small", endpoint, 32_768))
        val preparation = ContextPreparation(fakeStore, "worker-1", SummaryProvider(), config, "turn-1", "") { messages, _ ->
            AgentRequest("small", com.kaiser.rivet.agent.modelMessages(messages),
                "System", ReasoningLevel.Default, emptyList())
        }
        val messages = listOf(AgentMessage.user("Inspect"))
        assertEquals(messages, preparation.prepare(messages))
        assertEquals(1, estimates)
        assertEquals(0, compactions)
    }

    private fun preparation(sessions: CodingSessions, id: String, limit: Int,
                            provider: ProviderClient, priorSummary: String = ""): ContextPreparation {
        val config = ProviderConfig("test", ProviderType.Gemini, "Test", endpoint, "small",
            modelContextLimit = ModelContextLimit("small", endpoint, limit))
        return ContextPreparation(sessions, id, provider, config, "turn-$limit", priorSummary) { messages, _ ->
            AgentRequest("small", com.kaiser.rivet.agent.modelMessages(messages),
                "S".repeat(6000), ReasoningLevel.Default, emptyList())
        }
    }

    private class FailingSummaryProvider : ProviderClient {
        val requests = mutableListOf<AgentRequest>()
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "ok")
        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse {
            requests += request
            throw IllegalStateException("provider down")
        }
    }

    private class SummaryProvider : ProviderClient {
        val requests = mutableListOf<AgentRequest>()
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "ok")
        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse {
            requests += request
            return AgentResponse(text = """{"OPEN THREADS":["Inspect"]}""")
        }
    }
}

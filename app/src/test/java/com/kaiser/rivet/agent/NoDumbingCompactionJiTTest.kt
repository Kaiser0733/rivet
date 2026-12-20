package com.kaiser.rivet.agent

import com.kaiser.rivet.chat.ContextPreparation
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelContextLimit
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.ContextAttempt
import com.kaiser.rivet.storage.ContextEstimate
import com.kaiser.rivet.storage.ContextStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingCompactionJiTTest {
    @Test fun summaryContextSaysOlderTurnsWereRemovedAndNamesDroppedSections() {
        val fitted = requireNotNull(TaskCheckpoint(goal = "Ship", state = listOf("s".repeat(900), "latest")).fit(500))
        val text = InternalContext.summary(fitted.encode(), "project").internalContext!!.modelText()
        assertTrue(text, "Older turns were removed from the active conversation" in text)
        assertTrue(text, "search_archive" in text)
        val notice = fitted.modelText().lineSequence().first()
        assertTrue(notice, "Some older checkpoint details were omitted (STATE)" in notice)
    }

    @Test fun exactValuesOutlastUserQuotesWhenTheCheckpointHasToShrink() {
        val exact = listOf("EXACT-42")
        val quotes = listOf("quote-" + "q".repeat(240))
        val base = TaskCheckpoint(goal = "Ship", exactValues = exact)
        val limit = base.encode().toByteArray().size + 120
        val fitted = requireNotNull(TaskCheckpoint(goal = "Ship", exactValues = exact, userQuotes = quotes).fit(limit))

        assertEquals(exact, fitted.exactValues)
        assertTrue(fitted.userQuotes.isEmpty())
        val notice = fitted.modelText().lineSequence().first()
        assertTrue(notice, "USER QUOTES" in notice)
        assertFalse(notice, "EXACT VALUES" in notice)
    }

    @Test fun summariserInputCarriesPatchAndFileBodiesNotOnlyToolNames() {
        val patch = AgentToolCall("patch", "apply_patch",
            """{"path":"src/Fix.kt","expected_sha256":"abc","edits":[{"old_text":"val before = 1","new_text":"val after = 2\nassertEquals(\"exact-value-42\", actual)"}]}""")
        val patched = listOf(
            AgentMessage.user("Fix the test"),
            AgentMessage.assistant("", listOf(patch)),
            AgentMessage.tools(listOf(AgentToolResult("patch", "apply_patch", """{"ok":true}"""))),
        )
        val patchInput = AgentContext.summarizeInput(patched, maxBytes = 8192)
        assertTrue(patchInput, "val before = 1" in patchInput)
        assertTrue(patchInput, "exact-value-42" in patchInput)

        val write = AgentToolCall("write", "write_file",
            """{"path":"src/New.kt","expected_sha256":"abc","content":"class New { val marker = \"written-body\" }"}""")
        val written = listOf(
            AgentMessage.assistant("", listOf(write)),
            AgentMessage.tools(listOf(AgentToolResult("write", "write_file", """{"ok":true}"""))),
        )
        assertTrue("written-body" in AgentContext.summarizeInput(written, maxBytes = 8192))
    }

    @Test fun abbreviatedDigestPointsAtTheArchiveInsteadOfTheActiveConversation() {
        val removed = (0 until 12).map { AgentMessage.user("note-$it " + "x".repeat(400)) }

        val digest = AgentContext.summaryChunks(removed, maxBytes = 400, singlePass = true)

        assertTrue(digest.abbreviated)
        val text = digest.chunks.joinToString("")
        assertTrue(text, "search_archive" in text)
        assertTrue(text, "archive" in text)
    }

    @Test fun helperRequestAsksForFailingTestFactsAndSeesThePatchBody() = runBlocking {
        val endpoint = "https://example.invalid"
        val patch = AgentToolCall("patch", "apply_patch",
            """{"path":"src/Fix.kt","expected_sha256":"abc","edits":[{"old_text":"val before = 1","new_text":"val after = 2\n${"p".repeat(2000)}"}]}""")
        val history = listOf(
            AgentMessage.user("Old investigation " + "u".repeat(800)),
            AgentMessage.assistant("", listOf(patch)),
            AgentMessage.tools(listOf(AgentToolResult("patch", "apply_patch", """{"ok":true}"""))),
            AgentMessage.assistant("Analysis " + "a".repeat(3200)),
            AgentMessage.user("Continue the current fix"),
        )
        val provider = HelperProvider()
        var compacted: String? = null
        val store = object : ContextStore {
            override suspend fun compact(
                expected: List<AgentMessage>,
                retained: List<AgentMessage>,
                summary: String,
                attempt: ContextAttempt?,
                expectedSessionId: String?,
                summaryCoversRemoved: Boolean,
            ): List<AgentMessage> {
                compacted = summary
                return retained
            }
            override suspend fun recordContextFailure(sessionId: String, attempt: ContextAttempt) = Unit
            override suspend fun recordUsage(
                sessionId: String, turnId: String, providerId: String, model: String,
                usage: AgentUsage?, requestMessages: List<AgentMessage>, system: String,
                tools: List<AgentToolDefinition>, endpoint: String, providerType: ProviderType?,
                reasoning: ReasoningLevel,
            ) = Unit
            override suspend fun contextEstimate(
                sessionId: String, providerId: String, model: String, messages: List<AgentMessage>,
                system: String, tools: List<AgentToolDefinition>, endpoint: String, reasoning: ReasoningLevel,
            ) = ContextEstimate(5000L, "estimated")
        }
        val config = ProviderConfig("test", ProviderType.Gemini, "Test", endpoint, "small",
            modelContextLimit = ModelContextLimit("small", endpoint, 4096))
        val preparation = ContextPreparation(store, "session-1", provider, config, "turn-1", "") { messages, _ ->
            AgentRequest("small", modelMessages(messages), "S".repeat(6000), ReasoningLevel.Default, emptyList())
        }

        preparation.prepare(history)

        assertTrue(compacted != null)
        val helper = provider.requests.single { it.purpose == RequestPurpose.Compaction }
        assertTrue(helper.system, "failing test names" in helper.system && "line references" in helper.system)
        assertTrue(helper.messages.single().text, "val before = 1" in helper.messages.single().text)
    }

    private class HelperProvider : ProviderClient {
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

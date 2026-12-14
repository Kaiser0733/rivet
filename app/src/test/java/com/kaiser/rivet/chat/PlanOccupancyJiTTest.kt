package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.TokenEstimateSource
import com.kaiser.rivet.agent.modelMessages
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class PlanOccupancyJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val plan = ProviderConfig("fixture", ProviderType.ChatGptPlan, "Fixture",
        "https://api.openai.com/v1", "gpt-6.3-astra", ReasoningLevel.Low, manualContextWindowTokens = 32768)
    private val db by lazy { CodingSessions(app) }
    private var summaries = 0
    private val helper = object : ProviderClient {
        override suspend fun listModels() = emptyList<ModelInfo>()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            assertEquals(RequestPurpose.Compaction, request.purpose)
            summaries++
            return AgentResponse(text = """{"OPEN THREADS":["Inspect"]}""")
        }
    }

    private fun trace(n: Int) = AgentReasoning("chatgpt", plan.model, listOf(AgentReasoningBlock("t".repeat(n))))

    private fun history(firstTrace: AgentReasoning?, secondTrace: AgentReasoning? = null, size: Int = 14000) =
        listOf(AgentMessage.user("done?" + "x".repeat(size)),
            AgentMessage.assistant("original", reasoning = firstTrace),
            AgentMessage.user("next?"), AgentMessage.assistant("answer", reasoning = secondTrace),
            AgentMessage.user("new task"))

    private fun request(route: ProviderConfig, rows: List<AgentMessage>) = AgentRequest(
        route.model, modelMessages(rows, enforceWorkspace = true, freezeSentPrefix = true),
        "static", route.reasoning, emptyList())

    private suspend fun context(history: List<AgentMessage>): ContextPreparation {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val id = requireNotNull(db.load().id)
        db.save(history, interrupted = false)
        return ContextPreparation(db, id, helper, plan, "turn", "", useRequestEstimate = true) {
            rows, _ -> request(plan, rows)
        }
    }

    @Test fun oneUnsentTraceCannotTriggerAPaidSummary() = runBlocking {
        val past = history(trace(90000))
        val context = context(past)
        val actual = request(plan, past)
        val plain = request(plan, history(null))
        fun inputs(request: AgentRequest) = request.messages.flatMap { responsesInputItems(it) }
        assertTrue(inputs(actual) == inputs(plain))
        val before = ContextBudget.assess(plan, ContextBudget.estimateRequestTokens(actual), TokenEstimateSource.Estimated)
        assertTrue(before.shouldCompact)
        val retained = context.prepare(past)
        assertEquals(0, summaries)
        assertTrue(past == retained && past == db.load().messages)
        assertEquals(ContextBudget.estimateRequestTokens(plain), context.footprint(past))
        assertEquals(context.footprint(past), contextReadingForRequest(plan, actual).usedTokens)
    }

    @Test fun aSecondThoughtCannotPruneTheOlderOneForAnInvisibleSaving() = runBlocking {
        val past = history(trace(90000), trace(20))
        val retained = context(past).prepare(past)
        assertEquals(0, summaries)
        assertTrue(past == retained && past == db.load().messages)
    }

    @Test fun genuinelyLargeVisibleHistoryStillCompacts() = runBlocking {
        val past = history(trace(90000), size = 84000)
        val context = context(past)
        val retained = context.prepare(past)
        assertEquals(1, summaries)
        assertTrue(retained.contains(past.last()))
        assertTrue(db.load().summary.isNotBlank())
    }

    @Test fun signedReplayAndToolIdentityStayIntactOnTheRequestCopy() {
        val signed = AgentReasoning("gemini", "previous", listOf(AgentReasoningBlock("text", "signed")))
        val original = history(trace(300), signed) + listOf(
            AgentMessage.assistant("", listOf(AgentToolCall("id_1", "read_file", "{}")),
                transportState = "opaque", reasoning = trace(50)),
            AgentMessage.tools(listOf(AgentToolResult("id_1", "read_file", "receipt"))))
        val context = ContextPreparation(null, null, helper, plan, "turn", "") {
            rows, _ -> request(plan, rows)
        }
        val prepared = context.requestFor(original)
        assertEquals(signed, prepared.messages[3].reasoning)
        assertTrue(original.takeLast(2).first().reasoning != null)
        assertTrue(original.flatMap { responsesInputItems(it) } == prepared.messages.flatMap { responsesInputItems(it) })
        assertEquals("opaque", prepared.messages[5].transportState)
    }

    @Test fun otherRoutesKeepTheirOwnReplayAndBudget() = runBlocking {
        val proxy = plan.copy(baseUrl = "https://example.invalid/v1")
        for (route in listOf(proxy, plan.copy(type = ProviderType.OpenAi),
            plan.copy(type = ProviderType.Anthropic), plan.copy(type = ProviderType.Gemini))) {
            val signed = AgentReasoning(route.type.name.lowercase(), route.model,
                listOf(AgentReasoningBlock("recorded", signature = "opaque")))
            val rows = history(trace(90000), signed)
            val expected = request(route, rows)
            val context = ContextPreparation(null, null, helper, route, "turn", "") {
                messages, _ -> request(route, messages)
            }
            assertTrue(context.requestFor(rows) == expected)
            assertEquals(ContextBudget.estimateRequestTokens(expected), context.footprint(rows))
            assertEquals(context.footprint(rows), contextReadingForRequest(route, expected).usedTokens)
        }
    }
}

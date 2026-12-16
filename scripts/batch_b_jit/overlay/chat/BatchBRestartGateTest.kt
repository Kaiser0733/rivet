package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.workspace.WorkspaceText
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BatchBRestartGateTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val running = mutableListOf<ChatViewModel>()
    private val clock = Regex("""Current time: \d{4}-\d\d-\d\d \d\d:\d\d [^"]+? \([^)"]+\)\.""")
    private val review = "A useful finding names a changed line"
    private val diagnose = "A failed test is a clue"
    private fun String.hits(marker: String) = split(marker).size - 1
    private fun String.bytes() = encodeToByteArray().size
    private fun String.sha() = WorkspaceText.sha256(encodeToByteArray())

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun close() = runBlocking {
        running.toList().forEach { shut(it) }
        Dispatchers.resetMain()
    }

    private suspend fun shut(chat: ChatViewModel) {
        chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        running.remove(chat)
    }

    private suspend fun ChatViewModel.select(id: String) =
        withTimeout(12_000) { uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }

    private suspend fun ChatViewModel.done(answer: String) {
        val end = withTimeout(12_000) {
            uiState.first { !it.streaming && (it.error != null || it.messages.any { m -> m.text == answer }) }
        }
        assertNull(end.error)
        withTimeout(10_000) { runRegistry.activeRuns.first { end.currentSessionId !in it } }
    }

    @Test fun greetingRetryAndAppendAfterReopening() = roundTrip("Hello.", null)
    @Test fun selectedGuideRetryAndAppendAfterReopening() = roundTrip("/review-diff Check the sample.", review)
    @Test fun diagnosisRetryAndAppendAfterReopening() = roundTrip("/diagnose-test-failure Check the sample.", diagnose)

    private fun roundTrip(prompt: String, expected: String?) = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(id)
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val cfg = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture", server.url("/v1").toString(),
                "fixture-model", manualContextWindowTokens = 64_000)
            val route = ProviderRuntimeSource { ProviderRuntimeResult.Ready(cfg, "fixture-only") }
            fun open() = ChatViewModel(app, CodingSessions(app), route,
                { config, dummy -> OpenAiCompatibleClient(config, dummy) }).also { running += it }
            fun success(answer: String) {
                val json = """{"choices":[{"delta":{"content":"$answer"},"finish_reason":"stop"}]}"""
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: $json\n\ndata: [DONE]\n\n"))
            }
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Try fixture again."}}"""))
            success("Retried.")
            success("Reopened.")
            val first = open()
            first.select(id)
            assertTrue(first.send(prompt))
            withTimeout(12_000) { first.uiState.first { !it.streaming && it.error != null } }
            // The error can be visible before the unsuccessful run has released its slot.
            // Do not read that same error as the result of the explicit retry.
            withTimeout(10_000) { first.runRegistry.activeRuns.first { id !in it } }
            assertEquals("No silent retry", 1, server.requestCount)
            first.retryFailedTurn()
            first.done("Retried.")
            shut(first)
            val reopened = open()
            assertTrue(reopened.select(id).messages.any { it.text == "Retried." })
            assertTrue(reopened.send("One more example."))
            reopened.done("Reopened.")
            assertEquals("One attempt, one explicit retry and one follow-up", 3, server.requestCount)
            val bodies = List(3) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8() }
            val fixed = bodies.map { it.replace(clock, "Current time: fixture.") }
            val messages = fixed.map { Json.parseToJsonElement(it).jsonObject.getValue("messages").jsonArray }
            for ((i, wire) in fixed.withIndex()) {
                val old = messages[i].filter { "<available_skills>" in it.toString() }
                val less = old.fold(wire) { raw, msg -> raw.replace(msg.toString() + ",", "") }
                println("Restart ${prompt.substringBefore(' ')} $i raw=${bodies[i].bytes()} fixed=${wire.bytes()} sha=${wire.sha()} less=${less.bytes()} lessSha=${less.sha()} catalogue=${old.size} review=${wire.hits(review)} diagnose=${wire.hits(diagnose)}")
            }
            assertEquals("Retry kept its normalized request", fixed[0], fixed[1])
            assertEquals("Reopening preserved prior messages", messages[1].toList(), messages[2].take(messages[1].size))
            assertEquals("Reopening preserved tool schemas", fixed[1].substringAfter("],\"tools\":"),
                fixed[2].substringAfter("],\"tools\":"))
            assertEquals("Reopening appended, nothing else", fixed[1].substringBefore("],\"tools\":"),
                fixed[2].take(fixed[1].substringBefore("],\"tools\":").length))
            if (expected != null) {
                assertTrue("One selected guide in the initial request", fixed[0].hits(expected) == 1)
                assertTrue("Retry never duplicated the guide", fixed[1].hits(expected) == 1)
                assertTrue("Reopen never duplicated the guide", fixed[2].hits(expected) == 1)
            } else {
                assertFalse(fixed.any { review in it || diagnose in it || "rivetpack" in it })
            }
        }
    }

    @Test fun stoppingThenChangingChatAndModelNeverArmsTheOtherChat() = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        val first = requireNotNull(sessions.create(null).id)
        val next = requireNotNull(sessions.create(null).id)
        for (id in listOf(first, next)) sessions.clearAutoTitle(id)
        sessions.select(first)
        val one = ProviderConfig("one", ProviderType.OpenAiCompatible, "One", "https://one.invalid/v1",
            "fixture-first", manualContextWindowTokens = 64_000)
        val two = one.copy(id = "two", name = "Two", baseUrl = "https://two.invalid/v1", model = "fixture-second")
        val routes = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(one, "fixture")
            override suspend fun load(selection: SessionModelSelection?) =
                ProviderRuntimeResult.Ready(if (selection?.providerId == two.id) two else one, "fixture")
            override suspend fun restoreModel(selection: SessionModelSelection?) =
                selection ?: SessionModelSelection(one.id, one.model)
        }
        val requests = Channel<Pair<AgentRequest, CompletableDeferred<Unit>>>(Channel.UNLIMITED)
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                val finish = CompletableDeferred<Unit>()
                requests.send(request to finish)
                finish.await()
                return AgentResponse(text = "Complete: ${request.messages.last().text}")
            }
        }
        fun open() = ChatViewModel(app, CodingSessions(app), routes, { _, _ -> provider }).also { running += it }
        val chat = open()
        chat.select(first)
        assertTrue(chat.send("/review-diff Check one."))
        val (a, _) = withTimeout(10_000) { requests.receive() }
        assertEquals(one.model, a.model)
        val evidence = a.messages.filter { it.provenance == MessageProvenance.Evidence }
        assertFalse(review in a.system)
        assertEquals("Review body must be attributed to the selected turn", 1, evidence.joinToString { it.text }.hits(review))
        chat.stop()
        withTimeout(10_000) { chat.uiState.first { !it.streaming } }
        chat.resumeSession(next)
        chat.select(next)
        chat.setSessionModel(next, SessionModelSelection(two.id, two.model))
        assertTrue(chat.send("Second chat."))
        val (b, secondDone) = withTimeout(10_000) { requests.receive() }
        assertEquals(two.model, b.model)
        assertFalse(b.messages.any { review in it.text || "Check one" in it.text })
        secondDone.complete(Unit)
        chat.done("Complete: Second chat.")
        shut(chat)
        val reopened = open()
        assertEquals(two.model, reopened.select(next).modelSelection?.modelId)
        assertTrue(reopened.send("Next turn."))
        val (c, finalDone) = withTimeout(10_000) { requests.receive() }
        assertEquals(two.model, c.model)
        assertEquals(b.system, c.system)
        assertEquals(b.tools, c.tools)
        assertFalse(c.messages.any { review in it.text || "Check one" in it.text })
        finalDone.complete(Unit)
        reopened.done("Complete: Next turn.")
        assertTrue(requests.tryReceive().isFailure)
    }
}

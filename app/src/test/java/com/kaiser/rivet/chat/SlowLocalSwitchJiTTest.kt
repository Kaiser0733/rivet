package com.kaiser.rivet.chat

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SlowLocalSwitchJiTTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()
    private lateinit var sessions: CodingSessions
    private lateinit var first: String
    private lateinit var other: String
    private lateinit var chat: ChatViewModel
    private val firstStarted = CompletableDeferred<Unit>()
    private val finishFirst = CompletableDeferred<Unit>()
    private val checkingOther = CompletableDeferred<Unit>()
    private val releaseLookup = CompletableDeferred<Unit>()
    private val requests = mutableListOf<String>()
    private var failLookup = false

    private val source = object : ProviderRuntimeSource {
        override suspend fun load() = load(null)
        override suspend fun load(selection: SessionModelSelection?): ProviderRuntimeResult {
            val id = selection?.providerId ?: "A"
            if (id == "B") {
                checkingOther.complete(Unit)
                releaseLookup.await()
                if (failLookup) return ProviderRuntimeResult.Failure("Local model unavailable")
            }
            return ProviderRuntimeResult.Ready(ProviderConfig(id, ProviderType.Local, id, "local://test", id), "")
        }
    }

    private val provider = object : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "ok")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            val prompt = request.messages.single { it.text in setOf("ask A", "ask B", "fresh B") }.text
            requests += prompt
            if (prompt == "ask A") {
                firstStarted.complete(Unit)
                finishFirst.await()
            }
            return AgentResponse(text = "reply to $prompt")
        }
    }

    @Before fun setup() {
        Dispatchers.setMain(main)
        app.deleteDatabase("coding-sessions.db")
        sessions = CodingSessions(app)
    }

    @After fun cleanup() {
        try {
            runBlocking(main) {
                models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
                models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            Dispatchers.resetMain()
            main.close()
        }
    }

    private fun open(registry: SessionRunRegistry = SessionRunRegistry(app)): ChatViewModel =
        ChatViewModel(app, sessions, source, { _, _ -> provider }, runRegistry = registry).also { models += it }

    private suspend fun selected(id: String) = chat.uiState.first { it.ready && it.currentSessionId == id }

    private fun List<AgentMessage>.lines() = filter { it.role == AgentRole.User || it.role == AgentRole.Assistant }
        .map { it.text }

    private val saved = listOf("old B", "old reply B")
    private fun switching(savedHistory: Boolean = true, check: suspend () -> Unit) = runBlocking(main) {
        withTimeout(15_000) {
            AgentSessionStore(app).clear()
            first = requireNotNull(sessions.load().id)
            other = requireNotNull(sessions.create(null).id)
            for ((id, model) in listOf(first to "A", other to "B")) {
                sessions.rename(id, "Local $model")
                sessions.setModelSelection(id, SessionModelSelection(model, model))
            }
            if (savedHistory) sessions.save(
                listOf(AgentMessage.user(saved[0]), AgentMessage.assistant(saved[1])), false, other)
            sessions.select(first)
            chat = open()
            selected(first)
            assertTrue(chat.send("ask A"))
            firstStarted.await()
            chat.resumeSession(other)
            assertEquals(if (savedHistory) saved else emptyList<String>(), selected(other).messages.lines())
            assertTrue(chat.send("ask B"))
            checkingOther.await()
            chat.resumeSession(first)
            assertEquals(listOf("ask A"), selected(first).messages.lines())
            chat.resumeSession(other)
            selected(other)
            check()
        }
    }

    private suspend fun finishA() {
        finishFirst.complete(Unit)
        chat.runRegistry.activeRuns.first { first !in it }
        assertEquals(listOf("ask A", "reply to ask A"), sessions.recent(first).lines())
    }

    @Test fun firstMessageStaysVisibleBeforeLookupAndAfterBothTurnsFinish() = switching(savedHistory = false) {
        val whileLoading = chat.uiState.value
        finishA()
        releaseLookup.complete(Unit)
        chat.runRegistry.activeRuns.first { other in it }
        chat.runRegistry.activeRuns.first { other !in it }
        val expected = listOf("ask B", "reply to ask B")
        assertEquals(expected, sessions.recent(other).lines())
        assertEquals("Selected B must update without another switch", expected, chat.uiState.value.messages.lines())
        assertEquals(listOf("ask B"), whileLoading.messages.lines())
        assertTrue(whileLoading.streaming)
        assertEquals(listOf("ask A", "ask B"), requests)
    }

    @Test fun savedHistoryAndAcceptedMessageStayTogetherThroughTheLocalQueue() = switching {
        val pending = chat.uiState.value
        assertEquals("First B frame while lookup is held", saved + "ask B", pending.messages.lines())
        assertTrue(pending.streaming)
        releaseLookup.complete(Unit)
        val queued = chat.uiState.first { it.activity == "Waiting for the local model…" }
        assertEquals(saved + "ask B", queued.messages.lines())
        assertEquals(listOf("ask A"), requests)
        finishA()
        val expected = saved + listOf("ask B", "reply to ask B")
        assertEquals(expected, chat.uiState.first { !it.streaming }.messages.lines())
        assertEquals(expected, sessions.recent(other).lines())
        assertEquals(listOf("ask A", "ask B"), requests)
        chat = open()
        assertEquals(expected, selected(other).messages.lines())
    }

    @Test fun stopAfterSwitchCannotSendTheHeldMessageOrBlockTheNextSend() = switching {
        chat.stop()
        releaseLookup.complete(Unit)
        finishA()
        assertFalse(chat.uiState.value.streaming)
        assertEquals(saved, sessions.recent(other).lines())
        assertTrue(chat.send("fresh B"))
        chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "reply to fresh B" }
        assertEquals(listOf("ask A", "fresh B"), requests)
        assertEquals(saved + listOf("fresh B", "reply to fresh B"), sessions.recent(other).lines())
    }

    @Test fun providerFailureEndsLoadingOnTheSelectedHistory() = switching {
        finishA()
        failLookup = true
        releaseLookup.complete(Unit)
        chat.runRegistry.activeRuns.first { other in it }
        chat.runRegistry.activeRuns.first { other !in it }
        val failed = chat.uiState.value
        assertEquals(saved + "ask B", sessions.recent(other).lines())
        assertEquals(saved + "ask B", failed.messages.lines())
        assertFalse(failed.streaming)
        assertFalse(failed.error.isNullOrBlank())
        assertEquals(listOf("ask A"), requests)
    }

    @Test fun reopeningWhileLookupIsHeldReattachesTheAcceptedTurn() = switching {
        chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        chat = open(chat.runRegistry)
        assertEquals(saved + "ask B", selected(other).messages.lines())
        finishA()
        releaseLookup.complete(Unit)
        assertEquals(saved + listOf("ask B", "reply to ask B"),
            chat.uiState.first { !it.streaming }.messages.lines())
        assertEquals(listOf("ask A", "ask B"), requests)
    }
}

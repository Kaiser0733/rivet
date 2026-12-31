package com.kaiser.rivet.chat

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.providerTraffic
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RateLimitTurnJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store by lazy { CodingSessions(app) }
    private val models = mutableListOf<ChatViewModel>()
    private lateinit var id: String

    @Before fun prepare() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app.deleteDatabase("coding-sessions.db")
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
        AgentSessionStore(app).clear()
        providerTraffic.reset()
        id = requireNotNull(store.create(null).id)
        store.rename(id, "Manual")
    }

    @After fun finish() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        providerTraffic.reset()
        Dispatchers.resetMain()
    }

    private suspend fun open(config: ProviderConfig, client: ProviderClient): ChatViewModel {
        val vm = ChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> client })
        models += vm
        withTimeout(10_000) {
            vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
        }
        return vm
    }

    private fun config(id: String) = ProviderConfig(id, ProviderType.OpenAi, "Test",
        "https://$id.example.invalid/v1", "model-a")

    private fun isTitle(request: AgentRequest) = request.system.startsWith("Generate a concise title")

    @Test fun rateLimitedTurnShowsCountdownAndResumesAutomatically() = runBlocking<Unit> {
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (isTitle(request)) return AgentResponse("Fixture")
                return if (calls.incrementAndGet() == 1) throw ProviderError.RateLimited(retryAfterMs = 1_200)
                else AgentResponse("Recovered.")
            }
        }
        val vm = open(config("rate-wait"), client)
        assertTrue(vm.send("Ping"))
        val waiting = withTimeout(5_000) {
            vm.uiState.first { it.streaming && it.activity?.startsWith("Rate limited · resuming in") == true }
        }
        assertTrue(waiting.messages.any { it.role == AgentRole.User && it.text == "Ping" })
        val done = withTimeout(10_000) {
            vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Recovered." }
        }
        assertNull(done.error)
        assertEquals(2, calls.get())
        assertEquals(1, done.messages.count { it.role == AgentRole.User && it.text == "Ping" })
        val saved = store.load(id)
        assertFalse(saved.interrupted)
        assertEquals(listOf("Ping", "Recovered."),
            saved.messages.filter { it.role != AgentRole.Context }.map { it.text })
    }

    @Test fun stopDuringRateLimitWaitStopsAndKeepsTheTurnForResume() = runBlocking<Unit> {
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (isTitle(request)) return AgentResponse("Fixture")
                return if (calls.incrementAndGet() == 1) throw ProviderError.RateLimited(retryAfterMs = 5_000)
                else AgentResponse("Resumed.")
            }
        }
        val vm = open(config("rate-stop"), client)
        assertTrue(vm.send("Ping"))
        withTimeout(5_000) {
            vm.uiState.first { it.streaming && it.activity?.startsWith("Rate limited · resuming in") == true }
        }
        vm.stop()
        val stopped = withTimeout(5_000) {
            vm.uiState.first { !it.streaming && it.errorAction == ChatErrorAction.ResumeStopped }
        }
        assertEquals(1, calls.get())
        delay(150)
        assertEquals("Stop cancels the pending retry", 1, calls.get())
        assertEquals(ChatErrorAction.ResumeStopped, stopped.errorAction)
        assertEquals(listOf("Ping"), store.load(id).messages.filter { it.role != AgentRole.Context }.map { it.text })
        vm.retryVisibleFailure(stopped)
        val resumed = withTimeout(10_000) {
            vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Resumed." }
        }
        assertNull(resumed.error)
        assertEquals(2, calls.get())
        assertEquals(1, store.load(id).messages.count { it.role == AgentRole.User && it.text == "Ping" })
    }

    @Test fun switchingModelDuringRateLimitWaitResumesOnNewModelWithoutDuplicatingPrompt() = runBlocking<Unit> {
        val first = config("rate-switch")
        val second = first.copy(model = "model-b")
        val source = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(first, "key")
            override suspend fun load(selection: SessionModelSelection?) = ProviderRuntimeResult.Ready(
                if (selection?.modelId == "model-b") second else first, "key",
            )
        }
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (isTitle(request)) return AgentResponse("Fixture")
                requests += request.model
                if (request.model == "model-a") throw ProviderError.RateLimited(retryAfterMs = 5_000)
                return AgentResponse("Recovered on B.")
            }
        }
        val vm = ChatViewModel(app, store, source, { _, _ -> client })
        models += vm
        withTimeout(10_000) {
            vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
        }
        assertTrue(vm.send("Switch me"))
        withTimeout(5_000) {
            vm.uiState.first { it.streaming && it.activity?.startsWith("Rate limited · resuming in") == true }
        }
        vm.setSessionModel(id, SessionModelSelection("rate-switch", "model-b"))
        val done = withTimeout(10_000) {
            vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Recovered on B." }
        }
        assertNull(done.error)
        assertEquals(listOf("model-a", "model-b"), requests)
        assertEquals(1, done.messages.count { it.role == AgentRole.User && it.text == "Switch me" })
        val saved = store.load(id)
        assertEquals(listOf("Switch me", "Recovered on B."),
            saved.messages.filter { it.role != AgentRole.Context }.map { it.text })
    }
}

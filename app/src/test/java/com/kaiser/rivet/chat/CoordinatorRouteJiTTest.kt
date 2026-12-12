package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.actionIsCurrent
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CoordinatorRouteJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var chat: ChatViewModel? = null

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun close() = runBlocking {
        chat?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        chat?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        Dispatchers.resetMain()
    }

    @Test fun changedProviderAtDispatchWithdrawsTheCoordinatorScope() = scenario(change = true)
    @Test fun stableProviderAtDispatchKeepsTheCoordinatorScope() = scenario(change = false)
    @Test fun retryNeedsTheOriginalMessageRoute() = scenario(change = false, legacy = true)

    private fun scenario(change: Boolean, legacy: Boolean = false) = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        if (legacy) sessions.save(listOf(AgentMessage.user("Fixture turn.")), interrupted = true)
        val route = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Sample",
            "https://first.example.invalid/v1", "fixture-model")
        val live = java.util.concurrent.atomic.AtomicReference(route)
        val arrived = AtomicInteger()
        val attempts = AtomicInteger()
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (request.system.startsWith("Generate a concise title")) return AgentResponse(text = "Fixture")
                attempts.incrementAndGet()
                if (change) live.set(route.copy(baseUrl = "https://second.example.invalid/v1"))
                if (actionIsCurrent()) arrived.incrementAndGet()
                return AgentResponse(text = "Fixture complete.")
            }
        }
        val vm = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(live.get(), "fixture") }, { _, _ -> provider })
        chat = vm
        withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading } }
        if (legacy) assertTrue(vm.retryInterruptedTurn()) else assertTrue(vm.send("Fixture turn."))
        val done = withTimeout(10_000) {
            vm.uiState.first { !it.streaming && (it.error != null || attempts.get() > 0) }
        }
        assertEquals("An unpinned retry needs a new user turn", if (legacy) 0 else 1, attempts.get())
        assertEquals("The last local gate must see the current provider", if (legacy || change) 0 else 1, arrived.get())
        if (legacy) {
            assertTrue(done.error.orEmpty().contains("send", ignoreCase = true))
            assertTrue(sessions.load().messages.any { it.text == "Fixture turn." })
        }
    }
}

package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.MessageProvenance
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RetryScopeJiTTest {
    private val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
        "https://example.invalid/v1", "fixture-model")
    private val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") }
    private val current = requireNotNull(source.composerRoutePin(config))
    private val earlier = source.composerRoutePin(config.copy(baseUrl = "https://earlier.example.invalid/v1"))
    private val human = AgentMessage.user("Read one label.").copy(composerRoute = current)
    private val round = AgentMessage.user("Continue.").copy(goalRound = GoalRoundSource(2, 3))

    @Test fun incidentalObservationIsNotTheRetryTarget() = retry(listOf(human,
        AgentMessage.user("Ready.").copy(provenance = MessageProvenance.Observation)), expected = 1)

    @Test fun goalRoundUsesItsOwnRoute() = retry(listOf(human.copy(composerRoute = earlier),
        round.copy(composerRoute = current)), expected = 1)

    @Test fun changedGoalRouteCannotBorrowEarlierApproval() =
        retry(listOf(human, round.copy(composerRoute = earlier)), expected = 0)

    @Test fun oldUnpinnedRoundCannotBorrowEarlierApproval() = retry(listOf(human, round), expected = 0)

    private fun retry(events: List<AgentMessage>, expected: Int) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        sessions.save(events, interrupted = true)
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (!request.system.startsWith("Generate a concise title")) calls.incrementAndGet()
                return AgentResponse(text = "Done.")
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vm = ChatViewModel(app, sessions, source, { _, _ -> client })
        try {
            withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading } }
            assertTrue(vm.retryInterruptedTurn())
            val end = withTimeout(10_000) {
                vm.uiState.first { !it.streaming && (it.error != null || calls.get() > 0) }
            }
            assertEquals("Retry needs the interrupted turn's own route", expected, calls.get())
            if (expected == 0) assertTrue(end.error.orEmpty().contains("send", ignoreCase = true))
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

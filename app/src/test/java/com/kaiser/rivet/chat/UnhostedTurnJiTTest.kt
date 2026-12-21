package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class UnhostedTurnJiTTest {
    @Test fun serviceForegroundFailureStopsTheTurnWithAVisibleError() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        Dispatchers.setMain(Dispatchers.Unconfined)
        val started = CompletableDeferred<Unit>()
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val vm = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") },
            { _, _ -> provider })
        try {
            withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading } }
            assertTrue(vm.send("Keep working"))
            withTimeout(5_000) { started.await() }
            vm.managedProcesses.onForegroundServiceStarted(false)
            val failed = withTimeoutOrNull(5_000) { vm.uiState.first { !it.streaming && it.error != null } }
            assertNotNull("an unhosted turn must stop with a visible error", failed)
            assertEquals(ChatErrorAction.RetryTurn, failed!!.errorAction)
            assertTrue(failed.error.orEmpty(),
                "couldn't keep this turn running in the background" in failed.error.orEmpty())
            withTimeout(5_000) {
                while (vm.managedProcesses.activeTurnCount() != 0) delay(10)
            }
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

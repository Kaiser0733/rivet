package com.kaiser.rivet.chat

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PreDispatchRetryWaitJiTTest {
    @Test fun offlinePreDispatchFailureWaitsForValidatedNetworkBeforeRetrying() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        Dispatchers.setMain(Dispatchers.Unconfined)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (request.system.startsWith("Generate a concise title")) return AgentResponse("Fixture title")
                return if (calls.incrementAndGet() == 1) throw ProviderError.Network("dns")
                else AgentResponse("Back online.")
            }
        }
        val vm = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") },
            { _, _ -> client })
        try {
            withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading } }
            val absent = app.getSystemService(ConnectivityManager::class.java)
            assertFalse("fixture starts offline",
                absent.getNetworkCapabilities(absent.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            assertTrue(vm.send("Ping"))
            withTimeout(5_000) { while (calls.get() < 1) delay(10) }
            delay(900)
            assertEquals("offline turn must wait for the network instead of burning a retry", 1, calls.get())

            val cm = app.getSystemService(ConnectivityManager::class.java)
            val shadow = shadowOf(cm)
            val network = requireNotNull(cm.activeNetwork)
            val caps = ShadowNetworkCapabilities.newInstance().also {
                val shadowCaps = shadowOf(it)
                shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            shadow.setNetworkCapabilities(network, caps)
            withTimeout(5_000) { while (shadow.networkCallbacks.isEmpty()) delay(10) }
            shadow.networkCallbacks.toList().forEach { callback ->
                callback.onCapabilitiesChanged(network, caps)
                callback.onAvailable(network)
            }
            val done = withTimeout(10_000) {
                vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Back online." }
            }
            assertNull(done.error)
            assertEquals(2, calls.get())
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.browser.FirefoxPairing
import com.kaiser.rivet.browser.FirefoxRelayManager
import com.kaiser.rivet.browser.FirefoxRelayServer
import com.kaiser.rivet.browser.FirefoxRelayService
import com.kaiser.rivet.browser.FirefoxRelayStore
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserStateTruthJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private suspend fun firstRequest(choice: String?): AgentRequest {
        val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        if (choice != null) check(prefs.edit().putString("choice", choice).commit())
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        store.rename(id, "Browser state fixture")
        val requests = CopyOnWriteArrayList<AgentRequest>()
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                return AgentResponse(text = "Done")
            }
        }
        val vm = ChatViewModel(app, store,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture-key") }, { _, _ -> client })
        try {
            withTimeout(15_000) {
                vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
            }
            assertTrue(vm.send("What can you see?"))
            val done = withTimeout(15_000) {
                vm.uiState.first { !it.streaming && (it.error != null ||
                    it.messages.any { row -> row.text == "Done" }) }
            }
            assertEquals(null, done.error)
            return requests.single()
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    private fun stateText(request: AgentRequest): String =
        request.messages.first { it.text.contains("Current Rivet state") }.text

    @Test fun builtInBrowserIsDefaultAndStateLineTellsTheModelAgentToolsWork() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val request = firstRequest(choice = null)
        val names = request.tools.map { it.name }.filter { it.startsWith("browser_") }
        assertEquals(BrowserTools.definitions.map { it.name }, names)
        val state = stateText(request)
        assertTrue(state, "Browser: on" in state)
        assertFalse("model must not be told Browser: unknown when app knows the mode", "Browser: unknown" in state)
    }

    @Test fun firefoxTurnWithoutBrowserToolDoesNotStartRelayService() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        FirefoxRelayManager.stop(app)
        app.getSharedPreferences("firefox_relay", Context.MODE_PRIVATE).edit().clear().commit()
        val shadow = org.robolectric.Shadows.shadowOf(app)
        shadow.clearStartedServices()
        try {
            val request = firstRequest(choice = "firefox")
            val state = stateText(request)
            assertTrue(state, "Browser: Firefox selected but unavailable" in state)
            assertTrue(state, "Pair Firefox with the code shown in Rivet's Browser settings" in state)
            val relayStarts = shadow.allStartedServices.filter { intent ->
                intent.component?.className == FirefoxRelayService::class.java.name
            }
            assertTrue("a plain chat turn must not start the relay service", relayStarts.isEmpty())
            assertNull(FirefoxRelayManager.server())
        } finally {
            FirefoxRelayManager.stop(app)
        }
    }

    @Test fun firefoxSelectionAdvertisesSameToolsAndNamesPairing() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val store = object : FirefoxRelayStore {
            override fun load() = emptyList<FirefoxPairing>()
            override fun save(pairings: List<FirefoxPairing>) {}
        }
        val relay = FirefoxRelayServer(store, ports = listOf(0))
        relay.start()
        FirefoxRelayManager.attached(app, relay)
        try {
            val request = firstRequest(choice = "firefox")
            val allNames = request.tools.map { it.name }
            val names = allNames.filter { it.startsWith("browser_") }
            assertEquals(BrowserTools.definitions.map { it.name }, names)
            assertTrue("switching to Firefox must keep open_url", "open_url" in allNames)
            assertTrue("switching to Firefox must keep phone_shot", "phone_shot" in allNames)
            val state = stateText(request)
            assertTrue(state, "Browser: Firefox selected but unavailable" in state)
            assertTrue(state, "Pair Firefox with the code shown in Rivet's Browser settings" in state)
            assertFalse("model must not be told Browser: unknown when app knows the mode", "Browser: unknown" in state)
            assertFalse("model must not be told agent browsing is off for a firefox selection", "Browser: agent off" in state)
        } finally {
            relay.close()
            FirefoxRelayManager.detached(app, relay)
        }
    }
}

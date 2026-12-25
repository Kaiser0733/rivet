package com.kaiser.rivet.chat

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.browser.BrowserRuntime
import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserCompanionRunJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun chooseCompanion() {
        check(app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE).edit()
            .putString("choice", "companion").commit())
    }

    @Test fun missingCompanionDoesNotOpenWebViewThroughExistingSession() {
        chooseCompanion()
        val browser = BrowserRuntime.forApp(app, null)
        try {
            browser.userOpen()
            assertFalse(browser.state.value.visible)
            assertFalse(browser.state.value.rendererVisible)
        } finally { browser.close() }
    }

    @Test fun absentCompanionStillAdvertisesBrowserTools() = turn(companion = true)
    @Test fun companionToolCallNamesTheMissingAppAndNeverOpensWebView() =
        turn(companion = true, stale = true)
    @Test fun builtInIsStillDefault() = turn(companion = false)

    private fun turn(companion: Boolean, stale: Boolean = false) = runBlocking<Unit> {
        if (companion) chooseCompanion()
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        store.rename(id, "Browser fixture")
        val config = ProviderConfig("cloud", ProviderType.OpenAiCompatible, "Test", "https://example.invalid", "fixture")
        val requests = mutableListOf<AgentRequest>()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                if (stale && requests.size == 1)
                    return AgentResponse(toolCalls = listOf(AgentToolCall("outdated", "browser_status", "{}")))
                return AgentResponse("Done")
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vm = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(config, "fixture")
        }, { _, _ -> client })
        try {
            withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
            assertTrue(vm.send("Continue."))
            val done = withTimeout(15_000) { vm.uiState.first {
                !it.streaming && (it.error != null || it.messages.any { row -> row.text == "Done" })
            } }
            assertNull(done.error)
            assertEquals(if (stale) 2 else 1, requests.size)
            if (stale) {
                val result = store.load(id).messages.flatMap { it.toolResults }.single()
                assertTrue(result.content, result.error)
                assertTrue(result.content, result.content.contains("browser_companion_missing"))
                assertFalse(vm.browser.state.value.rendererVisible)
            }
            val advertised = requests.first().tools.filter { it.name.startsWith("browser_") }
            assertEquals(BrowserTools.definitions.map { it.name }, advertised.map { it.name })
            assertEquals(BrowserTools.definitions.map { it.parameters }, advertised.map { it.parameters })
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

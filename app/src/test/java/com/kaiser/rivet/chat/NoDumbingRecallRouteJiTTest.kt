package com.kaiser.rivet.chat

import android.app.Application
import android.content.Context
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.AgentResponse
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.AgentSessionStore
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NoDumbingRecallRouteJiTTest {
    private var viewModel: ChatViewModel? = null
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.getSharedPreferences("workspace", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() = runBlocking {
        viewModel?.let {
            it.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            it.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        viewModel = null
        Dispatchers.resetMain()
    }

    private suspend fun await(vm: ChatViewModel, predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeout(5_000) { vm.uiState.first(predicate) }

    @Test fun exactRecallQuestionGoesThroughTheModelWithArchiveEvidence() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        val sessions = CodingSessions(app)
        val id = sessions.load().id!!
        sessions.save(listOf(
            AgentMessage.user("The code word is juniper."),
            AgentMessage.assistant("Noted."),
            AgentMessage.user("Anything else?"),
            AgentMessage.assistant("Nothing else."),
        ), interrupted = false)
        sessions.clearAutoTitle(id)
        val provider = RecallProvider()
        val config = ProviderConfig("test", ProviderType.OpenAi, "Test",
            "https://example.invalid/v1", "test-model")
        val vm = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") }, { _, _ -> provider })
        viewModel = vm
        await(vm) { it.ready && !it.projectLoading }

        vm.send("What was the code word I gave you?")
        val state = await(vm) { !it.streaming && it.acceptedMessageCount == 1L }

        assertEquals("From the archive: juniper.", state.messages.last().text)
        val main = provider.requests.firstOrNull {
            it.purpose != RequestPurpose.Archive && it.purpose != RequestPurpose.Title &&
                it.tools.isNotEmpty()
        }
        assertNotNull("The coding model must receive the recall request", main)
        assertTrue(main!!.messages.any { it.text.contains("juniper") && it.text.contains("Historical archive") })
    }

    private class RecallProvider : ProviderClient {
        val requests = mutableListOf<AgentRequest>()
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection(): TestResult = TestResult(true, "ok")
        override suspend fun streamAgent(
            request: AgentRequest,
            onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit,
        ): AgentResponse {
            requests += request
            return when (request.purpose) {
                RequestPurpose.Archive -> AgentResponse(text = "code word")
                else -> AgentResponse(text = "From the archive: juniper.")
            }
        }
    }
}

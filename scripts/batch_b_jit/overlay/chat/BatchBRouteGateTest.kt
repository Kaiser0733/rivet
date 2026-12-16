package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.WorkspaceText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
class BatchBRouteGateTest {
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

    private val cloud = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
        "https://example.invalid/v1", "fixture-model", manualContextWindowTokens = 64_000)
    private val local = cloud.copy(type = ProviderType.Local, baseUrl = "local://",
        model = "Llama-3.2-1B-Instruct-Q4_K_M.gguf", manualContextWindowTokens = 4096, manualMaxOutputTokens = 1024)
    private val river = cloud.copy(model = "deepseek-ai/DeepSeek-V4.1-Flash-1017", baseUrl = "https://api.river.ai/v1")
    private val astra = cloud.copy(type = ProviderType.ChatGptPlan, model = "gpt-6.2-astra",
        reasoning = ReasoningLevel.Max, baseUrl = "https://api.openai.com/v1")

    @Test fun compactLocalHello() = turn(local)
    @Test fun riverHello() = turn(river)
    @Test fun astraHello() = turn(astra)
    @Test fun newerAstraHello() = turn(astra.copy(model = "gpt-6.3-astra"))
    @Test fun compactLocalReview() = turn(local, true)
    @Test fun riverReview() = turn(river, true)
    @Test fun astraReview() = turn(astra, true)
    @Test fun newerAstraReview() = turn(astra.copy(model = "gpt-6.3-astra"), true)

    private fun turn(cfg: ProviderConfig, selected: Boolean = false) = runBlocking<Unit> {
        val runs = mutableListOf<AgentRequest>()
        val fixture = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                runs += request
                return AgentResponse(text = "Finished.")
            }
        }
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(id)
        val vm = ChatViewModel(app, CodingSessions(app), ProviderRuntimeSource { ProviderRuntimeResult.Ready(cfg, "fixture") },
            { _, _ -> fixture }).also { running += it }
        vm.select(id)
        assertTrue(vm.send(if (selected) "/review-diff Hello." else "Hello."))
        vm.done("Finished.")
        val request = runs.single()
        fun components(r: AgentRequest) = buildString {
            append(r.system)
            for (m in r.messages) {
                append('\u0000').append(m.role).append(':').append(m.provenance).append(':')
                append(m.text.replace(clock, "Current time: fixture."))
            }
            for (tool in r.tools) append('\u0000').append(tool.name).append(tool.description).append(tool.parameters)
        }
        val all = components(request)
        val less = components(request.copy(messages = request.messages.filterNot { "<available_skills>" in it.text }))
        println("Tier ${cfg.model} selected=$selected n=${runs.size} tools=${request.tools.size} estimate=${ContextBudget.estimateRequestTokens(request)} raw=${all.bytes()} sha=${all.sha()} less=${less.bytes()} lessSha=${less.sha()} guide=${all.hits(review)}")
        assertEquals(cfg.type == ProviderType.Local, request.localWirePrepared)
        assertFalse(request.tools.any { it.name == "plugin_read" })
        assertFalse(review in request.system || diagnose in request.system)
        assertFalse(diagnose in all)
        if (selected) assertEquals(1, request.messages.filter { it.provenance == MessageProvenance.Evidence }.joinToString { it.text }.hits(review))
        else assertFalse(review in all)
    }
}

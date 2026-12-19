package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.storage.SessionModelSelection
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionPromptWireJiTTest {
    private val app = RuntimeEnvironment.getApplication()
    private val first = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
        "https://example.invalid/v1", "fixture-a")
    private val second = first.copy(model = "fixture-b")

    @Test fun providerRejectionBeforeAnyRequestDoesNotLockButAnAttemptDoes() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.rename(id, "Reject fixture")
        val failLoad = AtomicBoolean(true)
        val fixture = WireFixture { throw ProviderError.ProviderMessage("Fixture rejected the request.", 400) }
        val model = ChatViewModel(app, store, routes(failLoad), { _, _ -> fixture })
        val library = PromptPresetStore(app)
        val firstPreset = PromptPreset.custom(null, "First $id", "Use the first fixture guidance.")
        val picked = PromptPreset.custom(null, "Picked $id", "Batch related work and keep tool results short.")
        try {
            library.save(firstPreset, null)
            library.save(picked, null)
            ready(model, id)
            assertNull(model.selectPromptPreset(id, firstPreset))
            model.send("Before route check.")
            withTimeout(8_000) { model.uiState.first { !it.streaming && it.error != null } }
            idle(model, id)
            assertFalse(store.promptPresetSession(id).locked)
            assertTrue(fixture.requests.isEmpty)
            assertNull(model.selectPromptPreset(id, picked))
            failLoad.set(false)
            assertTrue(model.send("Actual attempt."))
            val sent = withTimeout(8_000) { fixture.requests.receive() }
            assertTrue(sent.system.contains(picked.prefix))
            assertTrue(store.promptPresetSession(id).locked)
            idle(model, id)
            assertFalse(store.selectPromptPreset(id, null))
            assertEquals(picked.choice(), store.userPrompt(id))
        } finally {
            shut(model)
            runBlocking { library.custom.first().filter { it.id in setOf(firstPreset.id, picked.id) }.forEach { library.remove(it.id, it.revision()) } }
            Dispatchers.resetMain()
        }
    }

    @Test fun immutablePresetSurvivesModelSwitchReopenAndManualCompaction() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.rename(id, "Preset wire fixture")
        val library = PromptPresetStore(app)
        val preset = PromptPreset.custom(null, "Fixture $id", "Prefix fixture: apricots.")
        val fixture = WireFixture { req ->
            if (req.purpose == RequestPurpose.Compaction) AgentResponse(text = """{"STATE":["Fixture state"]}""")
            else AgentResponse(text = "Fixture reply")
        }
        fun open() = ChatViewModel(app, CodingSessions(app), routes(), { _, _ -> fixture })
        var model = open()
        try {
            library.save(preset, null)
            ready(model, id)
            assertNull(model.selectPromptPreset(id, preset))
            assertTrue(model.send("Fixture seed " + "long detail ".repeat(750)))
            val a = fixture.nextConversation()
            idle(model, id)
            assertEquals(first.model, a.model)
            library.save(PromptPreset.custom(preset.id, preset.name, "Updated template."), preset.revision())
            model.setSessionModel(id, SessionModelSelection(first.id, second.model))
            assertTrue(model.send("Keep going."))
            val b = fixture.nextConversation()
            idle(model, id)
            assertEquals(second.model, b.model)
            assertEquals(a.system, b.system)
            assertEquals(a.tools, b.tools)
            assertEquals(a.messages, b.messages.take(a.messages.size))
            shut(model)
            model = open()
            ready(model, id)
            assertTrue(model.send("Continue with an example."))
            val c = fixture.nextConversation()
            idle(model, id)
            assertEquals(a.system, c.system)
            assertEquals(a.tools, c.tools)
            assertEquals(b.messages, c.messages.take(b.messages.size))
            // Manual deep compaction only buys a digest when there is genuinely
            // enough history to shorten. Seed the existing chat, not a new one.
            shut(model)
            val expanded = store.load(id).messages + buildList {
                repeat(220) { turn ->
                    add(AgentMessage.user("Earlier question $turn " + "u".repeat(2_900)))
                    add(AgentMessage.assistant("Earlier answer $turn " + "a".repeat(2_900)))
                }
            }
            store.save(expanded, false, id)
            model = open()
            ready(model, id)
            assertTrue(model.send("/compact"))
            idle(model, id)
            assertEquals(preset.choice(), store.userPrompt(id))
            assertTrue(model.send("After compaction."))
            val d = fixture.nextConversation()
            idle(model, id)
            assertTrue(fixture.compacted.get())
            assertEquals(a.system, d.system)
            assertEquals(a.tools, d.tools)
            assertFalse(d.messages.any { "agent-preset/selected" in it.text })
            assertEquals(1, "\\Q${preset.prefix}\\E".toRegex().findAll(d.system).count())
        } finally {
            shut(model)
            library.custom.first().firstOrNull { it.id == preset.id }?.let { library.remove(it.id, it.revision()) }
            Dispatchers.resetMain()
        }
    }

    @Test fun explicitStandardDoesNotChangePrefixWhenMovingToALeanProvider() {
        val lean = first.copy(type = ProviderType.ChatGptPlan, baseUrl = "https://api.openai.com/v1",
            model = "gpt-6.2-astra", reasoning = ReasoningLevel.Max)
        val tools = listOf(AgentToolDefinition("check", "Safe fixture", JsonObject(emptyMap())))
        val standard = PromptPreset("builtin-standard", "Standard", "Rivet’s usual guidance.").choice()
        assertEquals(PromptComposition.build(first, false, tools, standard),
            PromptComposition.build(lean, false, tools, standard))
    }

    private suspend fun ready(model: ChatViewModel, id: String) {
        withTimeout(15_000) { model.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
    }

    private suspend fun idle(model: ChatViewModel, id: String) {
        withTimeout(15_000) {
            do { delay(15) } while (model.uiState.value.streaming || model.uiState.value.compacting ||
                id in model.runRegistry.activeRuns.value || model.runRegistry.isQueued(id))
        }
    }

    private suspend fun shut(model: ChatViewModel) {
        model.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        model.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
    }

    private fun routes(fail: AtomicBoolean = AtomicBoolean(false)) = object : ProviderRuntimeSource {
        override suspend fun load() = load(null)
        override suspend fun load(selection: SessionModelSelection?) =
            if (fail.get()) ProviderRuntimeResult.Failure("Missing fixture route.")
            else ProviderRuntimeResult.Ready(if (selection?.modelId == second.model) second else first, "fixture-only")
        override suspend fun restoreModel(selection: SessionModelSelection?) =
            selection ?: SessionModelSelection(first.id, first.model)
    }

    private class WireFixture(val reply: (AgentRequest) -> AgentResponse) : ProviderClient {
        val requests = Channel<AgentRequest>(Channel.UNLIMITED)
        val compacted = AtomicBoolean(false)
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            if (request.purpose == RequestPurpose.Compaction) compacted.set(true)
            requests.send(request)
            return reply(request).also { onDelta(it.text) }
        }
        suspend fun nextConversation(): AgentRequest = withTimeout(15_000) {
            var request: AgentRequest
            do { request = requests.receive() } while (request.purpose != RequestPurpose.Conversation ||
                request.system.startsWith("Generate a concise title"))
            request
        }
    }
}

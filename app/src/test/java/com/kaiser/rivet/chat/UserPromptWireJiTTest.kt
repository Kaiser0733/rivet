package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UserPromptWireJiTTest {
    private val exact = "Prefer  test examples about apricots.\nKeep the final space. "
    private val custom = UserPromptChoice.edited(UserPromptMode.Custom, exact)
    private val first = ProviderConfig("river-fixture", ProviderType.OpenAiCompatible, "River fixture",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val second = ProviderConfig("astra-fixture", ProviderType.ChatGptPlan, "Astra fixture",
        "https://api.openai.com/v1", "gpt-6.2-astra", reasoning = ReasoningLevel.Max)

    @Test fun stopSwitchRepeatAndReopenRetainsExactlyTheAppliedCustomChoice() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val sessionId = requireNotNull(sessions.load().id)
        val requests = Channel<Pair<AgentRequest, CompletableDeferred<Unit>>>(Channel.UNLIMITED)
        val fixture = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                onDelta("Partial fixture answer.")
                val complete = CompletableDeferred<Unit>()
                requests.send(request to complete)
                complete.await()
                return AgentResponse(text = "Fixture complete.")
            }
        }
        val providers = object : ProviderRuntimeSource {
            override suspend fun load() = ProviderRuntimeResult.Ready(first, "fixture-only")
            override suspend fun load(selection: SessionModelSelection?) =
                ProviderRuntimeResult.Ready(if (selection?.providerId == second.id) second else first, "fixture-only")
            override suspend fun restoreModel(selection: SessionModelSelection?) =
                selection ?: SessionModelSelection(first.id, first.model)
        }
        fun open() = ChatViewModel(app, CodingSessions(app), providers, { _, _ -> fixture })
        suspend fun await(chat: ChatViewModel, predicate: (ChatUiState) -> Boolean) =
            withTimeout(8_000) { chat.uiState.first(predicate) }
        suspend fun shut(chat: ChatViewModel) {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        }

        val library = PromptPresetStore(app)
        val preset = PromptPreset.custom(null, "Stop " + sessionId.take(8), "", exact, "")
        library.save(preset, null)
        var chat = open()
        try {
            await(chat) { it.ready && !it.projectLoading && it.currentSessionId == sessionId }
            assertNull(chat.selectPromptPreset(sessionId, preset))
            assertTrue(chat.send("Give one example."))
            val (requestA, _) = withTimeout(8_000) { requests.receive() }
            assertEquals(first.model, requestA.model)
            assertEquals(1, occurrences(requestA.system))
            assertNotNull("The running turn must keep its own applied choice",
                chat.selectPromptPreset(sessionId, null))

            chat.stop()
            await(chat) { !it.streaming }
            chat.setSessionModel(sessionId, SessionModelSelection(second.id, second.model))
            assertTrue(chat.send("Another example, please."))
            val (requestB, finishB) = withTimeout(8_000) { requests.receive() }
            assertEquals(second.model, requestB.model)
            assertEquals(requestA.system, requestB.system)
            finishB.complete(Unit)
            await(chat) { !it.streaming && it.messages.any { message -> message.text == "Fixture complete." } }

            shut(chat)
            chat = open()
            await(chat) { it.ready && !it.projectLoading && it.currentSessionId == sessionId }
            assertEquals(preset.choice(), sessions.userPrompt(sessionId))
            assertTrue(chat.send("Last example."))
            val (requestC, finishC) = withTimeout(8_000) { requests.receive() }
            assertEquals(second.model, requestC.model)
            assertEquals(requestB.system, requestC.system)
            assertEquals(requestB.tools, requestC.tools)
            assertTrue(requestC.messages.take(requestB.messages.size) == requestB.messages)
            finishC.complete(Unit)
            await(chat) { !it.streaming }
        } finally {
            shut(chat)
            library.remove(preset.id, preset.revision())
            Dispatchers.resetMain()
        }
    }

    @Test fun allHostedSerializersCarryBlankAndCustomWithoutDuplicatingText() = runBlocking {
        val routes = listOf(first, second,
            first.copy(type = ProviderType.OpenAi, model = "wire-fixture"),
            first.copy(type = ProviderType.OpenRouter, model = "wire-fixture"),
            first.copy(type = ProviderType.Anthropic, model = "wire-fixture"),
            first.copy(type = ProviderType.Gemini, model = "wire-fixture"))
        for (route in routes) MockWebServer().use { server ->
            server.start()
            val adapter = providerClient(route.copy(baseUrl = server.url("/v1").toString().trimEnd('/')), "fixture-only")
            for (choice in listOf(UserPromptChoice.Blank, custom)) {
                val expected = PromptComposition.build(route, false, emptyList(), choice)
                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"Synthetic wire receipt"}"""))
                // The synthetic status makes one final-body capture. No provider is contacted.
                runCatching { adapter.streamAgent(AgentRequest(route.model, listOf(AgentMessage.user("Fixture")),
                    expected.system, route.reasoning, expected.tools), onDelta = {}) }
                val captured = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()
                val json = Json.parseToJsonElement(captured).jsonObject
                val system = when (route.type) {
                    ProviderType.ChatGptPlan -> json.getValue("instructions").jsonPrimitive.content
                    ProviderType.Anthropic -> json.getValue("system").let {
                        if (it is JsonPrimitive) it.content else it.jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
                    }
                    ProviderType.Gemini -> json.getValue("systemInstruction").jsonObject.getValue("parts")
                        .jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
                    else -> json.getValue("messages").jsonArray.first().jsonObject.getValue("content").jsonPrimitive.content
                }
                assertEquals(route.type.name, expected.system, system)
                assertEquals(if (choice.mode == UserPromptMode.Custom) 1 else 0, occurrences(system))
                assertFalse(system.contains("You are Rivet's coding agent"))
            }
        }
    }

    private fun occurrences(text: String): Int = Regex(Regex.escape(exact)).findAll(text).count()
}

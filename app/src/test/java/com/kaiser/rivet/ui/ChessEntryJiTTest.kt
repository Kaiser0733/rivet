package com.kaiser.rivet.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChessEntryJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    @Test fun drawerOpensChessWithoutTouchingRunningTask() = launch(Entry.Sidebar)
    @Test fun chatHeaderKeepsOnlyChatControlsWhileRunning() = launch(Entry.Header)
    @Test fun chessSlashOpensLocallyWithoutQueuingAnotherTask() = launch(Entry.Slash)

    private enum class Entry { Sidebar, Header, Slash }

    private fun launch(entry: Entry) {
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val config = ProviderConfig("chat", ProviderType.OpenAi, "Chat", "https://example.invalid/v1", "chat-model")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = error("No catalog requests")
            override suspend fun testConnection() = error("No probes")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit): AgentResponse {
                calls.incrementAndGet()
                assertEquals("chat-model", request.model)
                started.complete(Unit)
                finish.await()
                return AgentResponse("Original task finished")
            }
        }
        val chat = ChatViewModel(app, sessions, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") },
            { _, _ -> client })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val show = mutableStateOf(true)
        try {
            runBlocking { withTimeout(10_000) {
                chat.uiState.first { it.ready && !it.projectLoading }
                assertTrue(chat.send("Private task"))
                started.await()
            } }
            val id = chat.uiState.value.currentSessionId
            compose.setContent { if (show.value) RivetApp("test", chat, providers, models) }
            when (entry) {
                Entry.Sidebar -> {
                    compose.onNodeWithContentDescription("Open sidebar").performClick()
                    compose.onNodeWithText("Browser").assertIsDisplayed()
                    compose.onNodeWithText("Chess").assertIsDisplayed().performClick()
                }
                Entry.Header -> {
                    compose.onNodeWithContentDescription("Open tools").assertDoesNotExist()
                    compose.onNodeWithContentDescription("AI alarm").assertDoesNotExist()
                    compose.onNodeWithContentDescription("Open sidebar").performClick()
                    compose.onNodeWithText("Tools").performClick()
                    compose.onNodeWithText("Terminal").assertIsDisplayed()
                    compose.onNodeWithText("Chess").assertDoesNotExist()
                    compose.onNodeWithContentDescription("Back").performClick()
                    compose.onNodeWithContentDescription("Open sidebar").performClick()
                    compose.onNodeWithText("Chess").assertIsDisplayed().performClick()
                }
                Entry.Slash -> {
                    val composer = compose.onNode(hasSetTextAction())
                    composer.performTextInput("/chess")
                    compose.onNode(hasText("Chess") and hasText("Play against a saved API")).assertIsDisplayed()
                    composer.performImeAction()
                }
            }
            compose.onNodeWithText("Choose an opponent").assertIsDisplayed()
            compose.onNodeWithText("Private task").assertDoesNotExist()
            assertTrue(chat.uiState.value.streaming)
            assertEquals(id, chat.uiState.value.currentSessionId)
            finish.complete(Unit)
            compose.waitUntil(10_000) {
                val state = chat.uiState.value
                !state.streaming && state.messages.lastOrNull()?.text == "Original task finished"
            }
            compose.onNodeWithContentDescription("Back").performClick()
            if (entry != Entry.Slash) {
                compose.onNodeWithContentDescription("Open sidebar").performClick()
                compose.onNodeWithText("Chess").performClick()
                compose.onNodeWithContentDescription("Back").performClick()
            }
            compose.onNodeWithText("Original task finished").assertExists()
            assertEquals(id, chat.uiState.value.currentSessionId)
            assertEquals(1, calls.get())
        } finally {
            finish.complete(Unit)
            compose.runOnIdle { show.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }
}

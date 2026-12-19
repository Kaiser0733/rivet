package com.kaiser.rivet.ui

import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chess.ChessFixture
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.chess.ChessScreen
import com.kaiser.rivet.ui.chess.ChessViewModel
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.spec.SecretKeySpec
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h720dp")
class BackNavigationJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForDescription(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openTerminalFromChat(chat: ChatViewModel) {
        compose.onNodeWithContentDescription("Open sidebar").performSemanticsAction(SemanticsActions.OnClick)
        waitForText("Tools")
        compose.onNodeWithText("Tools").performSemanticsAction(SemanticsActions.OnClick)
        waitForText("Terminal")
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText("New terminal") or hasText("Open terminal"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("New terminal") or hasText("Open terminal")).performClick()
        waitForDescription("Back to chat")
    }

    @Test fun terminalBackAffordanceAndSystemBackReturnToChat() = withApp { chat, dispatcher ->
        openTerminalFromChat(chat)
        compose.onNodeWithContentDescription("Back to chat").performClick()
        waitForDescription("Open sidebar")
        compose.onNodeWithContentDescription("Open sidebar").assertIsDisplayed()

        openTerminalFromChat(chat)
        compose.runOnIdle { requireNotNull(dispatcher).onBackPressed() }
        waitForDescription("Open sidebar")
        compose.onNodeWithContentDescription("Open sidebar").assertIsDisplayed()
    }

    @Test fun chessSystemBackAndAffordanceReachTheirCallbacks() {
        ChessFixture().use { fixture ->
            runBlocking { fixture.save() }
            val model = ChessViewModel(SavedStateHandle(), fixture.api, timeout = 30_000)
            val back = AtomicInteger()
            val chat = AtomicInteger()
            val dispatcher = AtomicReference<OnBackPressedDispatcher>()
            val visible = mutableStateOf(true)
            try {
                compose.setContent {
                    if (visible.value) {
                        val d = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                        SideEffect { dispatcher.set(d) }
                        RivetTheme {
                            ChessScreen(model, running = false, approval = false, canSend = { true },
                                onChat = { chat.incrementAndGet() }, onBack = { back.incrementAndGet() })
                        }
                    }
                }
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    compose.onAllNodesWithText("Back to chat").fetchSemanticsNodes().isNotEmpty()
                }
                compose.runOnIdle { requireNotNull(dispatcher.get()).onBackPressed() }
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("system Back must reach the chess screen back", 1, back.get())
                compose.onNodeWithText("Back to chat").performClick()
                assertEquals(1, chat.get())
                compose.onNodeWithContentDescription("Back").performClick()
                assertEquals(2, back.get())
            } finally {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                runBlocking { model.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }

    private fun withApp(block: (ChatViewModel, OnBackPressedDispatcher) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val config = ProviderConfig("chat", ProviderType.OpenAiCompatible, "Chat",
            "https://example.invalid/v1", "chat-model")
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "OK")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse = AgentResponse("OK")
        }
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") },
            { _, _ -> client })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        val dispatcher = AtomicReference<OnBackPressedDispatcher>()
        try {
            runBlocking { withTimeout(30_000) { chat.uiState.first { it.ready && !it.projectLoading } } }
            compose.setContent {
                if (visible.value) {
                    val d = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                    SideEffect { dispatcher.set(d) }
                    RivetApp("test", chat, providers, models)
                }
            }
            waitForDescription("Open sidebar")
            block(chat, requireNotNull(dispatcher.get()))
            assertTrue(chat.uiState.value.ready)
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            chat.terminalSession.close()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }
}

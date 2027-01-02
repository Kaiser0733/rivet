package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.*
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class QuotaDialogJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun planDialogShowsTheReportedWindowAndResetWithManageUsage() {
        val app = RuntimeEnvironment.getApplication()
        val plan = ProviderConfig("quota-dialog-fixture", ProviderType.ChatGptPlan, "Fixture",
            "https://api.openai.com/v1", "gpt-6.3-astra", ReasoningLevel.Low)
        val store = ProviderStore(app)
        val previous = runBlocking { store.activeIdSnapshot() }
        runBlocking {
            store.save(plan)
            store.setActive(plan.id)
        }
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = error("No network")
            override suspend fun streamAgent(
                request: AgentRequest, onReasoning: (String) -> Unit, onDelta: (String) -> Unit,
            ): AgentResponse = throw httpError(429, """{"error":{"code":"subscription_sharing_usage_limit_exceeded",
                "limit_window_minutes":300,"resets_in_seconds":500,"message":"private fixture"}}""")
        }
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(plan, "fixture-only") }, { _, _ -> client })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        try {
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                providers.listState.value.activeId == plan.id && chat.uiState.value.run { ready && !projectLoading }
            }
            assertTrue(chat.send("One reply"))
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                chat.uiState.value.run { !streaming && error != null }
            }
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("Manage usage").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Manage usage").assertIsDisplayed()
            compose.onNode(hasAnyAncestor(isDialog()) and hasText("5-hour", substring = true)
                and hasText("Resets", substring = true)).assertIsDisplayed()
            compose.onNodeWithText("private fixture", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Close").performClick()
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("Manage usage").fetchSemanticsNodes().isEmpty()
            }
        } finally {
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope).forEach {
                    it.coroutineContext[Job]?.cancelAndJoin()
                }
                store.delete(plan.id)
                store.setActive(previous)
            }
        }
    }
}

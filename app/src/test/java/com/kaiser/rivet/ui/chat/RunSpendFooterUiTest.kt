package com.kaiser.rivet.ui.chat

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w800dp-h650dp")
class RunSpendFooterUiTest {
    @get:Rule val compose = createComposeRule()
    private val paid = ProviderConfig("r", ProviderType.OpenAiCompatible, "River",
        "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    private val free = paid.copy(id = "z", baseUrl = "https://api.z.ai/api/paas/v4", model = "glm-4.7-flash")

    @Before fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun resetMain() = Dispatchers.resetMain()

    private fun footer(main: ProviderConfig, titleUsage: AgentUsage, expected: String) {
        val app: Application = RuntimeEnvironment.getApplication()
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val chat = ChatViewModel(app, CodingSessions(app), ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(main, "fixture")
        }, { _, _ -> object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "OK")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                val isTitle = request.system.startsWith("Generate a concise title")
                // Model cost receipts can differ without silently switching the route
                // that receives the title's transcript. No destination changes here.
                val usage = if (isTitle) titleUsage else AgentUsage(10_000, 1_000)
                return AgentResponse(if (isTitle) "Fixture title" else "Run finished", usage = usage)
            }
        } })
        try {
            runBlocking {
                withTimeout(20_000) {
                    val previous = chat.uiState.first { it.ready && !it.projectLoading }.currentSessionId
                    chat.newSession()
                    chat.uiState.first { it.currentSessionId != previous && !it.projectLoading }
                    assertTrue(chat.send("Inspect the build"))
                    chat.uiState.first { !it.streaming && it.currentSessionTitle == "Fixture title" }
                }
            }
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            compose.onNodeWithText(expected).assertIsDisplayed()
            if (expected.startsWith("Known subtotal")) compose.onNodeWithText("Estimated run cost $0.0017").assertDoesNotExist()
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.viewModelScope.cancel()
        }
    }

    @Test fun theFooterLabelsAPartiallyPricedRun() =
        footer(paid, AgentUsage(totalTokens = 11_000), "Known subtotal $0.0017 (some calls unpriced)")

    @Test fun aFreeCallAfterAPaidOneLeavesTheFullAmountVisible() =
        footer(paid, AgentUsage(inputTokens = 0, outputTokens = 0, totalTokens = 0), "Estimated run cost $0.0017")

    @Test fun theFooterShowsAZeroRateAsFree() = footer(free, AgentUsage(10_000, 1_000), "Free ($0.00)")
}

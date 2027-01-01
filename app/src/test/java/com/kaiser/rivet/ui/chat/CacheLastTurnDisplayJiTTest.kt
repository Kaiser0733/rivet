package com.kaiser.rivet.ui.chat

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.CacheOutcome
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], qualifiers = "w800dp-h650dp")
class CacheLastTurnDisplayJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun footerShowsSessionAndLastTurnCachePercentSideBySide() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val config = ProviderConfig("cache-ui", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture")
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(config, "fixture")
        }, { _, _ -> error("The cache footer must never request a provider") })
        try {
            val id = runBlocking { withTimeout(10_000) {
                checkNotNull(chat.uiState.first { it.ready && !it.projectLoading }.currentSessionId)
            } }
            fun turn(turnId: String, input: Long, read: Long) = runBlocking {
                store.recordUsage(id, turnId, config.id, config.model,
                    AgentUsage(inputTokens = input, cacheReadTokens = read),
                    emptyList(), "", providerType = config.type)
                store.finishCacheAttempt(checkNotNull(store.beginCacheAttempt(id)), 1, 200,
                    CacheObservation(CacheOutcome.Complete, input, read))
            }
            turn("t1", 1_000, 990)
            turn("t2", 2_000, 1_760)
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Cache 91%").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText("Last turn 88%").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Cache 91%").assertIsDisplayed()
            compose.onNodeWithText("Last turn 88%").assertIsDisplayed()
        } finally {
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope).forEach {
                    it.coroutineContext[Job]?.cancelAndJoin()
                }
            }
            Dispatchers.resetMain()
        }
    }
}

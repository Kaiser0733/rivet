package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.RuntimeSnapshot
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp")
class CurrentChatStateJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun currentStateOpensTheOwnedSnapshotWithoutMakingADiscoveryCall() {
        val app = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val providerUi = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        Dispatchers.setMain(Dispatchers.Unconfined)
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Failure("No linked fixture API")
        }, clientFactory = { _, _ -> error("Current state must not call a provider") })
        try {
            val (mine, other) = runBlocking {
                withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } }
                val other = checkNotNull(store.create(null).id)
                val mine = checkNotNull(store.create(null).id)
                fun snapshot(jobs: List<String>, workspace: String? = null) = RuntimeSnapshot.updates(
                    emptyList(), workspace, RuntimeSnapshot.Facts(null, emptyList(), AutonomyMode.Ask, false, jobs = jobs))
                store.save(listOf(AgentMessage.user("Any updates about SECRET_BILLING?")) +
                    snapshot(listOf("OLDER_CASE")) + snapshot(listOf("MY_LOCAL_JOB")) +
                    snapshot(listOf("WRONG_PROJECT"), "other-project"), false, mine)
                store.save(listOf(AgentMessage.user("New chat")), false, other)
                chat.resumeSession(mine)
                withTimeout(10_000) { chat.uiState.first { it.currentSessionId == mine && !it.projectLoading && it.ready } }
                mine to other
            }
            compose.setContent { ChatScreen(chat, providerUi, {}, {}, {}) }
            compose.onNodeWithText("Current state").performClick()
            compose.onNodeWithText("Local jobs: MY_LOCAL_JOB", substring = true).assertExists()
            compose.onNodeWithText("account: unknown", substring = true).assertExists()
            compose.onNodeWithText("OLDER_CASE", substring = true).assertDoesNotExist()
            compose.onNodeWithText("WRONG_PROJECT", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Close", useUnmergedTree = true).performClick()
            compose.onNodeWithText("Current state").assertIsDisplayed()

            compose.runOnIdle { chat.resumeSession(other) }
            runBlocking {
                withTimeout(10_000) { chat.uiState.first { it.currentSessionId == other && !it.projectLoading && it.ready } }
                check(store.load(mine).messages.any { "MY_LOCAL_JOB" in it.internalContext?.content.orEmpty() })
            }
            compose.onNodeWithText("Current state").performClick()
            compose.onNodeWithText("No state has been recorded for this chat yet.").assertExists()
            compose.onNodeWithText("MY_LOCAL_JOB", substring = true).assertDoesNotExist()
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providerUi.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}

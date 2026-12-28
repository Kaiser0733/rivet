package com.kaiser.rivet.ui.chat

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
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
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp")
@LooperMode(LooperMode.Mode.PAUSED)
class CurrentChatStateJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    @Test fun currentStateButtonOpensOnlyTheOwnedSnapshot() = walk(withMeter = false)

    @Test fun narrowComposerShowsAOneTapStateActionBesideTheContextMeter() = walk(withMeter = true)

    @Test @Config(qualifiers = "w780dp-h360dp-land")
    fun wideComposerShowsAOneTapStateActionBesideTheContextMeter() = walk(withMeter = true)

    private fun walk(withMeter: Boolean) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val config = if (withMeter) ProviderConfig("meter-fixture", ProviderType.OpenAiCompatible,
            "Meter fixture", "https://example.invalid/v1", "fixture-model") else null
        val providers = ComposerProviderFixture(app, files.newFolder(), config)
        val meter = SemanticsMatcher("context and usage meter") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show context and usage" &&
                !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text)
        }
        val stateButton = hasText("Current state") and hasClickAction()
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
            compose.setContent { ChatScreen(chat, providers.model, {}, {}, {}) }
            if (withMeter) compose.waitForDisplayed(compose.onNode(meter))
            compose.onNode(stateButton).assertIsDisplayed().performClick()
            compose.onNodeWithText("Local jobs: MY_LOCAL_JOB", substring = true).assertExists()
            compose.onNodeWithText("account: unknown", substring = true).assertExists()
            compose.onNodeWithText("OLDER_CASE", substring = true).assertDoesNotExist()
            compose.onNodeWithText("WRONG_PROJECT", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Close", useUnmergedTree = true).performClick()
            compose.onNode(stateButton).assertIsDisplayed()
            if (withMeter) {
                compose.onNode(meter).assertIsDisplayed().performClick()
                compose.onNodeWithText("This chat’s context").assertIsDisplayed()
                compose.onNodeWithText("Done").performClick()
                compose.onNode(stateButton).assertIsDisplayed()
            }

            compose.runOnIdle { chat.resumeSession(other) }
            runBlocking {
                withTimeout(10_000) { chat.uiState.first { it.currentSessionId == other && !it.projectLoading && it.ready } }
                check(store.load(mine).messages.any { "MY_LOCAL_JOB" in it.internalContext?.content.orEmpty() })
            }
            compose.onNode(stateButton).assertIsDisplayed().performClick()
            compose.onNodeWithText("No state has been recorded for this chat yet.").assertExists()
            compose.onNodeWithText("MY_LOCAL_JOB", substring = true).assertDoesNotExist()
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.model.viewModelScope.cancel()
            providers.close()
            Dispatchers.resetMain()
        }
    }
}

package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.storage.PromptPresetStore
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class SessionPresetEntryJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    @Test fun newChatShowsOnePickerAndDraftSelectionDoesNotSend() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val fixture = ProviderConfig("local-fixture", ProviderType.OpenAiCompatible, "Offline",
            "https://example.invalid/v1", "test-model")
        val providers = ComposerProviderFixture(app, files.newFolder())
        val store = CodingSessions(app)
        val library = PromptPresetStore(app)
        val custom = PromptPreset.custom(null, "Draft fixture preset", "Use the draft fixture guidance.")
        runBlocking { library.save(custom, null) }
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(fixture, "not-a-provider-key")
        }, { _, _ -> error("Opening and choosing a preset must not call any provider") })
        try {
            runBlocking {
                withTimeout(15_000) {
                    chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId != null }
                }
            }
            compose.setContent { ChatScreen(chat, providers.model, {}, {}, {}) }
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription("System prompt preset").fetchSemanticsNodes().isNotEmpty()
            }
            val currentState = compose.onNode(hasText("Current state") and hasClickAction())
            compose.waitForDisplayed(currentState)
            currentState.assertIsDisplayed().performClick()
            compose.onNodeWithText("No state has been recorded for this chat yet.").assertIsDisplayed()
            compose.onNodeWithText("Close", useUnmergedTree = true).performClick()
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                runCatching {
                    compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled()
                }.isSuccess
            }
            compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
            compose.onNodeWithText("Built-in").assertDoesNotExist()
            compose.onNode(hasText("Default") and hasText("Use this chat’s original instructions.")).assertIsDisplayed()
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idle()
                runCatching {
                    compose.onNode(androidx.compose.ui.test.hasScrollToIndexAction())
                        .performScrollToNode(hasText(custom.name))
                }.isSuccess
            }
            compose.onNodeWithText(custom.name).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(custom.name).fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodesWithText("Manage presets").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(custom.name).assertIsDisplayed()
            check(runBlocking { store.load().messages.isEmpty() })
            check(runBlocking { store.userPrompt(requireNotNull(store.load().id)).text == custom.prefix })
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.model.viewModelScope.cancel()
            providers.close()
            Dispatchers.resetMain()
            runBlocking {
                library.custom.first().find { it.id == custom.id }?.let { library.remove(it.id, it.revision()) }
            }
        }
    }
}

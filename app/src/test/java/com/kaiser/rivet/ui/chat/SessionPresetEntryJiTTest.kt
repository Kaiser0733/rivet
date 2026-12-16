package com.kaiser.rivet.ui.chat

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
@LooperMode(LooperMode.Mode.PAUSED)
class SessionPresetEntryJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun newChatShowsOnePickerAndDraftSelectionDoesNotSend() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val fixture = ProviderConfig("local-fixture", ProviderType.OpenAiCompatible, "Offline",
            "https://example.invalid/v1", "test-model")
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val store = CodingSessions(app)
        val chat = ChatViewModel(app, store, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(fixture, "not-a-provider-key")
        }, { _, _ -> error("Opening and choosing a preset must not call any provider") })
        try {
            runBlocking {
                withTimeout(15_000) {
                    chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId != null }
                }
            }
            compose.setContent { ChatScreen(chat, providers, {}, {}, {}) }
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription("System prompt preset").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Current state").assertIsDisplayed().performClick()
            compose.onNodeWithText("No state has been recorded for this chat yet.").assertIsDisplayed()
            compose.onNodeWithText("Close", useUnmergedTree = true).performClick()
            compose.onNodeWithContentDescription("System prompt preset").assertIsEnabled().performClick()
            compose.onNodeWithText("Built-in").assertIsDisplayed()
            compose.onNodeWithText("Standard").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("Standard").fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodesWithText("Built-in").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("Standard").assertIsDisplayed()
            check(runBlocking { store.load().messages.isEmpty() })
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}

package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.RivetApp
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w420dp-h780dp")
class PromptChoiceEntryTest {
    @get:Rule val compose = createComposeRule()
    @Before fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun resetMain() = Dispatchers.resetMain()

    @Test fun blankSurvivesACancelledCustomEditAndReopen() {
        val app = RuntimeEnvironment.getApplication()
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("This fixture never sends") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        try {
            compose.setContent { if (visible.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithContentDescription("Open sidebar").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Autonomy").assertExists()
            assertEquals("Settings must expose the system prompt editor", 1,
                compose.onAllNodesWithText("System prompt").fetchSemanticsNodes().size)
            compose.onNodeWithText("System prompt").performClick()
            compose.onNodeWithText("Blank").performClick()
            compose.onNodeWithText("Save for new chats").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText("Saved for new chats.").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText("Custom").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Keep examples about apricots.")
            compose.onNodeWithText("Cancel").performScrollTo().performClick()
            compose.onNodeWithText("Blank").assertIsSelected()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("System prompt").performClick()
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText("Blank").assertIsSelected() }.isSuccess
            }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }
}

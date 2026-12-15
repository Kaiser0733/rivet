package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasSetTextAction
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
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptStore
import com.kaiser.rivet.ui.RivetApp
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w420dp-h780dp")
class UserPromptSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun restoreDispatcher() = Dispatchers.resetMain()

    @Test fun blankIsDistinctFromDefaultAndCancel() {
        val app = RuntimeEnvironment.getApplication()
        val settings = UserPromptStore(app)
        val previous = runBlocking {
            val before = settings.choice.first()
            settings.save(UserPromptChoice.Defaults)
            before
        }
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("This fixture does not send a turn") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        fun awaitChoice(label: String) {
            // A preference read is real disk I/O, not part of Compose's frame clock.
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText(label).assertIsSelected() }.isSuccess
            }
        }
        try {
            compose.setContent { if (visible.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithContentDescription("Open sidebar").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("System prompt").performClick()
            awaitChoice("Defaults")
            compose.onNodeWithText("Save for new chats").assertIsNotEnabled()
            compose.onNodeWithText("Blank").performClick()
            compose.onNodeWithText("Save for new chats").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                runCatching { compose.onNodeWithText("Saved for new chats.").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText("Defaults").performClick()
            compose.onNodeWithText("Cancel").performScrollTo().performClick()
            compose.onNodeWithText("Blank").assertIsSelected()
            compose.onNodeWithText("Custom").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Keep examples about apricots.")
            compose.onNodeWithText("Cancel").performScrollTo().performClick()
            compose.onNodeWithText("Blank").assertIsSelected()

            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("System prompt").performClick()
            awaitChoice("Blank")
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
                settings.save(previous)
            }
        }
    }
}

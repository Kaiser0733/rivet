package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.RivetApp
import com.kaiser.rivet.ui.chat.ComposerProviderFixture
import com.kaiser.rivet.ui.chat.waitForDisplayed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertFalse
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
@Config(sdk = [28], qualifiers = "w420dp-h780dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PresetOnlySettingsJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    @Test fun removedEditorIsNotARoute() {
        assertFalse(SettingsSection.entries.any { it.title() == "System prompt" || it.name == "UserPrompt" })
    }

    @Test fun settingsAndFirstProviderSetupHaveNoGlobalPromptEditor() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("Opening Settings must not contact a provider") })
        val providers = ComposerProviderFixture(app, files.newFolder())
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        try {
            compose.setContent { if (visible.value) RivetApp("2.2.0", chat, providers.model, models) }
            compose.onNodeWithContentDescription("Open sidebar").performClick()
            compose.onNodeWithText("Settings").performClick()
            val accounts = compose.onNodeWithText("Account & providers")
            compose.waitForDisplayed(accounts)
            compose.onNodeWithText("System prompt").assertDoesNotExist()
            accounts.performClick()
            val connect = compose.onNodeWithText("Connect a provider")
            compose.waitForDisplayed(connect)
            connect.performClick()
            compose.onNodeWithText("Start offline").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("System prompt").assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.model.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
            providers.close()
            Dispatchers.resetMain()
        }
    }
}

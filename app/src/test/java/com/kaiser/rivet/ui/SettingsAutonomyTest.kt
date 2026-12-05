package com.kaiser.rivet.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.storage.AutonomyStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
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
class SettingsAutonomyTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun restoreDispatcher() = Dispatchers.resetMain()

    @Test fun settingsShowsAndUpdatesTheModeUsedByChat() {
        val app = RuntimeEnvironment.getApplication()
        val store = AutonomyStore(app)
        val original = runBlocking { store.mode.first() }
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("This fixture does not send a turn") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        try {
            runBlocking { store.setMode(AutonomyMode.BasicYolo) }
            compose.setContent { if (visible.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithText("Basic YOLO").assertIsDisplayed()
            compose.onNodeWithContentDescription("Open sidebar").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Autonomy").performClick()
            compose.onNodeWithText("Basic YOLO").assertIsSelected()
            compose.onNodeWithText("Ask").performClick()
            compose.waitUntil(5_000) { runBlocking { store.mode.first() } == AutonomyMode.Ask }
            compose.onNodeWithText("Ask").assertIsSelected()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("Basic YOLO").assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            runBlocking {
                store.setMode(original)
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }
}

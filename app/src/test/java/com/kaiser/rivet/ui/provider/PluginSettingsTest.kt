package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w420dp-h780dp")
class PluginSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun restoreDispatcher() = Dispatchers.resetMain()

    @Test fun reviewCancelInstallDisabledReopenAndRemove() {
        val app = RuntimeEnvironment.getApplication()
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("Local review must not send a turn") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        fun await(text: String) {
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText(text).performScrollTo().assertIsDisplayed() }.isSuccess
            }
        }
        try {
            compose.setContent { if (visible.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithContentDescription("Open sidebar").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Plugins").assertExists()
            tap("Plugins")
            await("No packs installed")
            tap("Review sample")
            await("Bundled with Rivet")
            tap("Cancel")
            await("No packs installed")
            tap("Review sample")
            await("Bundled with Rivet")
            compose.onNodeWithText("Install pack").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().assertHasClickAction().performTouchInput { click() }
            await("Installed")
            await("Open a project chat to enable this pack.")
            compose.onNodeWithText("Example only · Fictional project").assertDoesNotExist()
            compose.onNodeWithText("Enable for this project").assertDoesNotExist()
            compose.onNodeWithContentDescription("Back").performClick()
            tap("Plugins")
            await("Project overview")
            tap("Project overview")
            await("Disabled · No project access")
            compose.onNodeWithText("Enable").assertDoesNotExist()
            compose.onNodeWithText("Try on this project").assertDoesNotExist()
            tap("Remove")
            await("Remove pack")
            tap("Remove pack")
            await("No packs installed")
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

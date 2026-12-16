package com.kaiser.rivet.ui.provider

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h720dp")
class BrowserSettingsJiTTest {
    @get:Rule val compose = createComposeRule()
    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun restoreDispatcher() = Dispatchers.resetMain()

    @Test fun missingAppShowsWhyAndDoesNotChangeBrowserEvenOnSecondTry() = walk(false)
    @Test fun missingSelectedAppCanBeExplicitlySwitchedOff() = walk(true)

    private fun walk(companionSelected: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
        if (companionSelected) check(prefs.edit().putString("choice", "companion").commit())
        val chat = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("An engine change cannot start a turn") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val visible = mutableStateOf(true)
        fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
            .assertIsEnabled().performTouchInput { click() }
        fun await(text: String) {
            compose.waitUntil(8_000) {
                runCatching { compose.onNodeWithText(text).performScrollTo().assertIsDisplayed() }.isSuccess
            }
        }
        try {
            runBlocking { withTimeout(10_000) { chat.uiState.first { it.ready && !it.projectLoading } } }
            compose.setContent { if (visible.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithContentDescription("Open sidebar").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Settings").performSemanticsAction(SemanticsActions.OnClick)
            await("Browser memory")
            tap("Choose app")
            compose.onNodeWithText("Switching closes open pages. Tabs and logins stay separate.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Agent tools work here.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Only you can browse and sign in here.").performScrollTo().assertIsDisplayed()
            if (companionSelected) {
                await("Using Rivet Browser")
                tap("Open Rivet Browser")
                await("Install the matching Rivet Browser app first.")
                Assert.assertEquals("companion", prefs.getString("choice", null))
                tap("Use built-in browser")
                await("Using the built-in browser")
                Assert.assertEquals("built_in", prefs.getString("choice", null))
            } else {
                repeat(2) {
                    tap("Use Rivet Browser")
                    await("Install the matching Rivet Browser app first.")
                    await("Using the built-in browser")
                }
                Assert.assertFalse(prefs.contains("choice"))
            }
            Assert.assertFalse(chat.browser.state.value.visible)
            Assert.assertFalse(chat.browser.state.value.rendererVisible)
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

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
import com.kaiser.rivet.browser.BrowserBackend
import com.kaiser.rivet.browser.FirefoxPairing
import com.kaiser.rivet.browser.FirefoxRelayManager
import com.kaiser.rivet.browser.FirefoxRelayServer
import com.kaiser.rivet.browser.FirefoxRelayStore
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

    @Test fun selectingFirefoxShowsPairingCodeInstructionsAndFallsBackToBuiltIn() = walk(null)
    @Test fun selectedFirefoxShowsPairingCardAndCanSwitchBack() = walk("firefox")
    @Test fun disabledChoiceShowsBrowsingIsOffInTheListRow() = walk("disabled")

    private fun walk(choice: String?) {
        val app = RuntimeEnvironment.getApplication()
        val store = object : FirefoxRelayStore {
            override fun load() = emptyList<FirefoxPairing>()
            override fun save(pairings: List<FirefoxPairing>) {}
        }
        val relay = FirefoxRelayServer(store, ports = listOf(0))
        relay.start()
        FirefoxRelayManager.attached(app, relay)
        val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        if (choice != null) check(prefs.edit().putString("choice", choice).commit())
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
            val expectedSummary = when (choice) {
                "firefox" -> "Using Firefox"
                "disabled" -> "Browsing is off"
                else -> "Using the built-in browser"
            }
            compose.onNodeWithText("Choose app").assertDoesNotExist()
            await(expectedSummary)
            tap(expectedSummary)
            compose.onNodeWithText("Switching closes open pages. Tabs and logins stay separate.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Agent tools work here.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Agent tools drive Firefox through the extension relay.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Use Rivet Browser").assertDoesNotExist()
            if (choice == "firefox") {
                await("Using Firefox")
                await("Pair Firefox")
                await("Pairing code")
                await("Get extension")
                Assert.assertEquals("firefox", prefs.getString("choice", null))
                tap("Use built-in browser")
                await("Using the built-in browser")
                Assert.assertEquals("built_in", prefs.getString("choice", null))
            } else if (choice == null) {
                tap("Use Firefox")
                await("Using Firefox")
                await("Pair Firefox")
                await("Pairing code")
                Assert.assertEquals("firefox", prefs.getString("choice", null))
                tap("Use built-in browser")
                await("Using the built-in browser")
                Assert.assertEquals("built_in", prefs.getString("choice", null))
            } else {
                Assert.assertEquals("disabled", prefs.getString("choice", null))
            }
            Assert.assertFalse(chat.browser.state.value.visible)
            Assert.assertFalse(chat.browser.state.value.rendererVisible)
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            relay.close()
            FirefoxRelayManager.detached(app, relay)
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }
}

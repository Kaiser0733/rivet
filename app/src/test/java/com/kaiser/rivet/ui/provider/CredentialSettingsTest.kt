package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.ui.RivetThemeMode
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
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class CredentialSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun settingsOffersOnlyAnOfflineCardAndAsksEvenInYolo() {
        val providers = ProvidersViewModel(RuntimeEnvironment.getApplication(), SecretKeySpec(ByteArray(32), "AES"))
        val visible = mutableStateOf(true)
        try {
            compose.setContent {
                if (visible.value) SettingsScreen(
                    viewModel = providers, versionName = "test", onClose = {},
                    onEditProvider = {}, onNewProvider = {},
                    themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                    appearanceError = null, autonomyMode = AutonomyMode.Yolo, autonomySaving = false,
                    autonomyError = null, onAutonomyChange = {},
                )
            }
            compose.onNodeWithText("Account & providers").assertIsDisplayed()
            compose.onNodeWithText("Credentials").performScrollTo().performClick()
            compose.onNodeWithText("How to use").assertIsDisplayed()
            compose.onNodeWithText("No keys or network requests.").assertDoesNotExist()
            compose.onNodeWithText("How to use").performClick()
            compose.onNodeWithText("No keys or network requests.").assertIsDisplayed()
            compose.onNodeWithText("How to use").performClick()
            compose.onNodeWithText("demo-owner/sample-project").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Use once").assertDoesNotExist()
            compose.onNodeWithText("Review mock check").performScrollTo().performClick()
            compose.onNodeWithText("api.github.com", substring = true).assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Not now").performClick()
            compose.onNodeWithText("Mock · Not sent.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Review mock check").performScrollTo().performClick()
            compose.onNodeWithText("Use once").performClick()
            compose.onNodeWithText("Mock · Repository metadata access confirmed for this check.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Use once").assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            runBlocking { providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        }
    }
}

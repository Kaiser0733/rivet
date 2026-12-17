package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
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
class GitHubTerminalLoginJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun realGitHubSettingsSayTerminalLoginIsSeparateAndShellCanReadIt() {
        val providers = ProvidersViewModel(RuntimeEnvironment.getApplication(), SecretKeySpec(ByteArray(32), "AES"))
        val active = mutableStateOf(true)
        try {
            compose.setContent {
                if (active.value) SettingsScreen(
                    viewModel = providers, versionName = "test", onClose = {},
                    onEditProvider = {}, onNewProvider = {},
                    themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                    appearanceError = null, autonomyMode = AutonomyMode.Yolo, autonomySaving = false,
                    autonomyError = null, onAutonomyChange = {},
                )
            }
            compose.onNodeWithText("Account & providers").performScrollTo().performClick()
            compose.onNodeWithText("GitHub").performScrollTo().performClick()
            for (copy in listOf("Terminal login is separate", "gh auth login", "can read credentials saved by gh")) {
                compose.onNodeWithText(copy, substring = true).performScrollTo().assertIsDisplayed()
            }
        } finally {
            compose.runOnIdle { active.value = false }
            compose.waitForIdle()
            runBlocking { providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        }
    }
}

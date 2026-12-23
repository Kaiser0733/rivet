package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class CredentialsWithoutDemoJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun settingsDoesNotOfferCredentialsOrTheOfflineDemo() = withSettings {
        val listLeaks = demoCopy()
        val hasCredentials = compose.onAllNodesWithText("Credentials").fetchSemanticsNodes().isNotEmpty()
        val credentialsLeaks = if (hasCredentials) {
            compose.onNodeWithText("Credentials").performScrollTo().performClick()
            demoCopy()
        } else {
            emptyList()
        }
        assertTrue(
            "Credentials row: $hasCredentials; Settings demo copy: $listLeaks; Credentials demo copy: $credentialsLeaks",
            !hasCredentials && listLeaks.isEmpty() && credentialsLeaks.isEmpty(),
        )
    }

    @Test fun restoringTheRemovedPageReturnsToSettings() = withSettings { restoreSection ->
        compose.onNodeWithText("Account & providers").performScrollTo().performClick()
        compose.onNodeWithText("Connect a provider").assertIsDisplayed()
        restoreSection(SettingsSection.Credentials)
        val leaked = demoCopy()
        assertTrue("Restored the removed Credentials page: $leaked", leaked.isEmpty())
        compose.onNodeWithText("Account & providers").assertIsDisplayed()
        compose.onNodeWithText("Credentials").assertDoesNotExist()
    }

    @Test fun modelProviderAndGitHubSettingsStillOpen() = withSettings {
        compose.onNodeWithText("Account & providers").performScrollTo().performClick()
        compose.onNodeWithText("Connect a provider").assertIsDisplayed()
        compose.onNodeWithText("GitHub").performScrollTo().performClick()
        assertEquals(2, compose.onAllNodesWithText("GitHub").fetchSemanticsNodes().size)
    }

    private fun demoCopy() =
        listOf("offline demo", "demo-owner", "Review mock check", "Simulated response", "Mock ·")
            .filter { text ->
                compose.onAllNodesWithText(text, substring = true, ignoreCase = true, useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

    private fun withSettings(test: (restoreSection: (SettingsSection) -> Unit) -> Unit) {
        val providers = ProvidersViewModel(RuntimeEnvironment.getApplication(), SecretKeySpec(ByteArray(32), "AES"))
        val active = mutableStateOf(true)
        val registry = mutableStateOf(SaveableStateRegistry(null) { true })
        try {
            compose.setContent {
                if (active.value) CompositionLocalProvider(LocalSaveableStateRegistry provides registry.value) {
                    SettingsScreen(
                        viewModel = providers, versionName = "test", onClose = {},
                        onEditProvider = {}, onNewProvider = {},
                        themeMode = RivetThemeMode.System, themeSaving = false, onThemeChange = {},
                        appearanceError = null, autonomyMode = AutonomyMode.Yolo, autonomySaving = false,
                        autonomyError = null, onAutonomyChange = {},
                    )
                }
            }
            compose.onNodeWithText("Account & providers").assertIsDisplayed()
            test { section ->
                val saved = compose.runOnIdle { registry.value.performSave() }
                fun savedSection(value: Any?): Any? = (value as? State<*>)?.value
                fun isProviders(value: Any?): Boolean {
                    val section = savedSection(value)
                    return section == "Providers" || section == SettingsSection.Providers
                }
                val providerEntries = saved.values.flatten().count(::isProviders)
                assertEquals("Expected the actual Settings section in the saveable state", 1, providerEntries)
                val previousVersion = saved.mapValues { (_, values) ->
                    values.map { value ->
                        if (isProviders(value)) mutableStateOf(section.name) else value
                    }
                }
                compose.runOnIdle { active.value = false }
                compose.waitForIdle()
                compose.runOnIdle {
                    registry.value = SaveableStateRegistry(previousVersion) { true }
                    active.value = true
                }
            }
        } finally {
            compose.runOnIdle { active.value = false }
            compose.waitForIdle()
            runBlocking { providers.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        }
    }
}

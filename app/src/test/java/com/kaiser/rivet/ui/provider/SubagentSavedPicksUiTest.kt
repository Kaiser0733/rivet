package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.subagent.PoolEntry
import com.kaiser.rivet.subagent.SubagentPoolState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class SubagentSavedPicksUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun absentModelsStayVisibleAcrossModeChangesAndBecomeCheckedAgain() {
        val provider = ProviderConfig("cloud", ProviderType.OpenAi, "OpenAI", "https://example.invalid", "chat")
        val userPick = PoolEntry(provider.id, "worker", provider.baseUrl)
        val state = mutableStateOf(SubagentPoolState(entries = listOf(userPick), fixed = userPick.copy(model = "fixed")))
        val configs = mutableStateOf(emptyList<ProviderConfig>())
        var forgotten: PoolEntry? = null
        compose.setContent {
            SubagentsSettings(state.value, configs.value, onAllowAgentChoice = {}, onToggleModel = {},
                onFixedModel = {}, onForget = { forgotten = it })
        }
        compose.onNodeWithText("Unavailable").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("worker").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No models selected", substring = true).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(allowAgentChoice = false) }
        compose.onNodeWithText("fixed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remove").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(state.value.fixed, forgotten)
            state.value = state.value.copy(allowAgentChoice = true)
            configs.value = listOf(provider)
        }
        compose.onNodeWithText("Unavailable").assertDoesNotExist()
        compose.onNodeWithText("1 selected").performScrollTo().assertIsDisplayed()
    }
}

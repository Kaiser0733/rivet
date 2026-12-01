package com.kaiser.rivet.ui.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.ui.RivetApp
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w420dp-h780dp")
class ApprovalNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun restoreDispatcher() = Dispatchers.resetMain()

    @Test fun aPendingApprovalLeavesTheSidebarUsableAndReportsItsLapseInSettings() {
        val app = RuntimeEnvironment.getApplication()
        val chat = ChatViewModel(app)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val gate = chat.runRegistry.approvals
        try {
            compose.setContent { RivetApp("test", chat, providers, models) }
            compose.waitUntil(5_000) { chat.uiState.value.ready }
            val session = chat.uiState.value.currentSessionId
            chat.viewModelScope.launch {
                gate.await(AgentApprovalRequest(
                    AgentToolCall("approval", "run_command", "{}"),
                    "Run command", "Show the project files", sessionId = session,
                ))
            }
            compose.waitUntil(5_000) { chat.uiState.value.pendingApproval != null }
            compose.onNodeWithText("Show the project files").assertIsDisplayed()
            fun openSettings() {
                compose.onNodeWithContentDescription("Open sidebar").performClick()
                compose.onNodeWithText("RIVET").assertIsDisplayed()
                compose.onNodeWithContentDescription("Settings").performClick()
                compose.onNodeWithText("Show the project files").assertDoesNotExist()
            }
            openSettings()
            assertNotNull(gate.pending.value)

            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("Show the project files").assertIsDisplayed()
            openSettings()
            compose.runOnIdle { gate.cancelSession(session) }
            compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == "The pending approval ended." }
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.viewModelScope.cancel()
            models.viewModelScope.cancel()
        }
    }
}

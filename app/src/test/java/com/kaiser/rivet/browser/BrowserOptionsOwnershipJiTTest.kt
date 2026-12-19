package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.ui.browser.BrowserScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserOptionsOwnershipJiTTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var session: BrowserSession

    @Before fun start() {
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(): MutableStateFlow<BrowserUiState> =
        BrowserSession::class.java.getDeclaredField("_state").let {
            it.isAccessible = true
            it.get(session) as MutableStateFlow<BrowserUiState>
        }

    private fun showBrowser() {
        compose.setContent {
            BrowserScreen(session, onClose = {}, browserSettings = null, hostContent = {})
        }
    }

    private fun openPageOptions() {
        compose.onNodeWithContentDescription("Browser menu").performClick()
        compose.onNodeWithText("Page options").performClick()
    }

    @Test fun ownershipRowIsAlwaysPresentAndExplainsWhyThereIsNothingToTakeWhenIdle() {
        state().value = state().value.copy(
            visible = true, url = "https://example.test/", pageReady = true, rendererVisible = true,
            agentRunActive = false, agentRendererUse = false, driving = BrowserDriving.Agent, notice = null,
        )
        showBrowser()
        openPageOptions()
        compose.onNodeWithText("Take control").assertIsDisplayed().performClick()
        compose.onNodeWithText("Rivet isn't driving the browser right now.").assertIsDisplayed()
        compose.onNodeWithText("Take control").assertIsDisplayed()
        assertEquals(BrowserDriving.Agent, session.state.value.driving)
    }

    @Test fun activeAgentVisualOwnershipFlipAndHandBackStayUnchanged() {
        session.beginAgentRun("chat", "run")
        state().value = state().value.copy(
            visible = true, url = "https://example.test/", pageReady = true, rendererVisible = true,
            agentRendererUse = true, driving = BrowserDriving.Agent, notice = null,
        )
        showBrowser()
        openPageOptions()
        compose.onNodeWithText("Take control").performClick()
        assertEquals(BrowserDriving.User, session.state.value.driving)
        compose.onNodeWithText("You're driving. Rivet is paused.").assertIsDisplayed()
        compose.onNodeWithText("Hand back").performClick()
        assertEquals(BrowserDriving.Agent, session.state.value.driving)
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("You're driving. Rivet is paused.").fetchSemanticsNodes().isEmpty()
        }
        openPageOptions()
        compose.onNodeWithText("Take control").assertIsDisplayed().performClick()
        assertEquals(BrowserDriving.User, session.state.value.driving)
        session.handBack()
        assertEquals(BrowserDriving.Agent, session.state.value.driving)
    }
}

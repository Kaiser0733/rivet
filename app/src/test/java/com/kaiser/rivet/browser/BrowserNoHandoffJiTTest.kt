package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.ui.browser.BrowserScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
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
class BrowserNoHandoffJiTTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var session: BrowserSession

    @Suppress("UNCHECKED_CAST")
    private fun state(): MutableStateFlow<BrowserUiState> = BrowserSession::class.java.getDeclaredField("_state").let {
        it.isAccessible = true
        it.get(session) as MutableStateFlow<BrowserUiState>
    }

    @Before fun start() {
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
    }

    @Test fun pageOptionsNoLongerOfferTakeControlOrHandBack() {
        session.beginAgentRun("chat", "run")
        state().value = state().value.copy(
            visible = true, url = "https://example.test/", pageReady = true, rendererVisible = true,
            agentRendererUse = true, notice = null,
        )
        compose.setContent { BrowserScreen(session, onClose = {}, browserSettings = null, hostContent = {}) }
        compose.onNodeWithContentDescription("Browser menu").performClick()
        compose.onNodeWithText("Page options").performClick()
        compose.onNodeWithText("Take control").assertDoesNotExist()
        compose.onNodeWithText("Hand back").assertDoesNotExist()
    }

    @Test fun legacyTakeControlStateCannotPauseAnAgentTool() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val tools = BrowserTools(session, app, null, null, "run")
        session.beginAgentRun("chat", "run")
        state().value = state().value.copy(
            visible = true, url = "https://example.org/", pageReady = true,
            rendererVisible = true, agentRendererUse = true, notice = null,
        )
        // Parent builds expose takeControl(); its state must not block tools after the refactor.
        runCatching { session.javaClass.getMethod("takeControl").invoke(session) }
        val reset = AgentToolCall("reset-paused", "browser_reset", """{"reopen":false}""")
        val result = tools.prepare(reset)!!.execute()
        assertFalse(result.content, "browser_user_driving" in result.content)
        assertFalse(result.content, JSONObject(result.content).optString("state") == "browser_user_driving")
    }
}

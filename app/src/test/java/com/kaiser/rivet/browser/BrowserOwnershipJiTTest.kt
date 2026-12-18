package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

/** Drives the ownership handlers used by the built-in browser's pill buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserOwnershipJiTTest {
    @Suppress("UNCHECKED_CAST")
    private fun stateOf(session: BrowserSession) = BrowserSession::class.java.getDeclaredField("_state").let {
        it.isAccessible = true
        it.get(session) as MutableStateFlow<BrowserUiState>
    }

    @Test fun ownershipHandlerFlipsDrivingPausesAgentAndExplainsBlockedTransfer() = runBlocking<Unit> {
        val app: Application = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        val session = BrowserSession(app, null)
        val tools = BrowserTools(session, app, null, null, "run")
        session.beginAgentRun("chat", "run")
        val state = stateOf(session)
        state.value = state.value.copy(visible = true, url = "https://example.org/", pageReady = true,
            rendererVisible = true, agentRendererUse = true, driving = BrowserDriving.Agent, notice = null)

        // Same method the Take control pill calls.
        session.takeControl()
        assertEquals(BrowserDriving.User, session.state.value.driving)

        // The agent must pause: reset/close/read and every other page action now report user driving.
        val reset = AgentToolCall("reset-paused", "browser_reset", """{"reopen":false}""")
        val paused = tools.prepare(reset)!!.execute()
        assertEquals("browser_user_driving", JSONObject(paused.content).optString("state"))
        assertTrue(session.state.value.pageReady)

        // Same method the Hand back pill calls.
        session.handBack()
        assertEquals(BrowserDriving.Agent, session.state.value.driving)
        val resumed = tools.prepare(reset)!!.execute()
        assertFalse(JSONObject(resumed.content).optString("error") == "browser_user_driving")

        // A refused transfer explains itself instead of silently doing nothing.
        state.value = state.value.copy(agentRunActive = true, agentRendererUse = false,
            rendererVisible = true, driving = BrowserDriving.Agent, notice = null)
        session.takeControl()
        assertEquals(BrowserDriving.Agent, session.state.value.driving)
        val reason = session.state.value.notice
        assertNotNull("a blocked takeover must show plain feedback", reason)
        assertTrue(reason!!, "page view" in reason || "browser" in reason)
    }
}

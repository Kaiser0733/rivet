package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.AgentBrowserPort
import com.kaiser.rivet.browser.companion.engine.AgentShot
import com.kaiser.rivet.browser.companion.engine.EvalOutcome
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserBridgeRecoveryJiTTest {
    private class ScriptedHooks : AgentBrowserPort {
        var evalHandler: (String, Boolean, (EvalOutcome) -> Unit) -> Unit = { _, _, done ->
            done(EvalOutcome.Value("{\"ok\":true}"))
        }
        var shotHandler: ((AgentShot?) -> Unit) -> Unit = { done ->
            done(AgentShot(720, 1280, "d2VicA=="))
        }
        var respawnHandler: ((Boolean) -> Unit) -> Unit = { done -> done(true) }
        var viewport = 720 to 1280
        var evalCalls = 0
        var shotCalls = 0
        var respawnCalls = 0

        override fun evalJs(script: String, mainWorld: Boolean, completed: (String?) -> Unit) {
            evalJsOutcome(script, mainWorld) { outcome ->
                completed((outcome as? EvalOutcome.Value)?.text)
            }
        }

        override fun evalJsOutcome(script: String, mainWorld: Boolean, completed: (EvalOutcome) -> Unit) {
            evalCalls++
            evalHandler(script, mainWorld, completed)
        }

        override fun keyEvent(keyCode: Int, metaState: Int, action: String, holdMs: Int, completed: (Boolean) -> Unit) =
            completed(true)

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, completed: (Boolean) -> Unit) = completed(true)

        override fun screenshot(maxWidth: Int, completed: (AgentShot?) -> Unit) {
            shotCalls++
            shotHandler(completed)
        }

        override fun clearSiteData(completed: (Boolean) -> Unit) = completed(true)

        override fun viewportSize(): Pair<Int, Int> = viewport
        override fun respawnRenderer(completed: (Boolean) -> Unit) {
            respawnCalls++
            respawnHandler(completed)
        }
    }

    private fun drainMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun settledBrowser(control: BrowserControl, port: InertPort): ManualBrowser {
        val browser = ManualBrowser(control, port)
        browser.go("https://example.com/")
        val page = BrowserPage(browser.slot, UUID.randomUUID(), 1L, UUID.randomUUID(), PageClass.PUBLIC)
        browser.settled(port.load, page, BrowserAddressPolicy.web("https://example.com/"), setOf(History.RELOAD))
        return browser
    }

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walk())
    }

    @Test fun statusHealthyIsFalseWhenRealEvalProbeFails() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = ScriptedHooks().apply {
            evalHandler = { _, _, done -> done(EvalOutcome.Failed("renderer_unresponsive", "Bridge disconnected")) }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("status", "{}") { replies.add(it) }
        drainMain()
        assertEquals(1, replies.size)
        val body = JSONObject(replies.single().body)
        assertTrue("status must run a real eval round-trip", hooks.evalCalls >= 1)
        assertFalse(body.toString(), body.optBoolean("healthy", true))
        assertTrue(body.toString(), body.optString("status_detail").isNotBlank())
        driver.close()
    }

    @Test fun deadBridgeRespawnsOnceAndRetriesScript() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = ScriptedHooks().apply {
            evalHandler = { _, _, done ->
                if (evalCalls == 1) done(EvalOutcome.Failed("renderer_unresponsive", "Bridge dead"))
                else done(EvalOutcome.Value("{\"ok\":true,\"value\":\"Example\"}"))
            }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"document.title\",\"main_world\":true}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.respawnCalls)
        assertEquals(2, hooks.evalCalls)
        assertTrue(replies.single().body, replies.single().ok)
        assertTrue(replies.single().body.contains("Example"))
        driver.close()
    }

    @Test fun repeatedDeadBridgeFailureDoesNotStackRespawns() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = ScriptedHooks().apply {
            evalHandler = { _, _, done -> done(EvalOutcome.Failed("renderer_unresponsive", "Bridge dead")) }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"document.title\"}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.respawnCalls)
        assertFalse(replies.single().ok)
        assertEquals("renderer_unresponsive", replies.single().code)
        assertTrue(replies.single().body, replies.single().body.contains("automatic recovery"))
        driver.close()
    }

    @Test fun slowPageReturnsPageSlowWithoutRespawn() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = ScriptedHooks().apply {
            evalHandler = { _, _, done -> done(EvalOutcome.Failed("page_slow", "Page busy")) }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"while(true){}\"}") { replies.add(it) }
        drainMain()
        assertEquals(0, hooks.respawnCalls)
        assertFalse(replies.single().ok)
        assertEquals("page_slow", replies.single().code)
        driver.close()
    }

    @Test fun zeroViewportRespawnsOnceAndRetriesScreenshot() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = ScriptedHooks().apply {
            viewport = 0 to 0
            respawnHandler = { done ->
                viewport = 720 to 1280
                done(true)
            }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("shot", "{}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.respawnCalls)
        assertTrue(replies.single().body, replies.single().ok)
        assertEquals(720, JSONObject(replies.single().body).optInt("width"))
        driver.close()
    }

    @Test fun closingMidRecoveryCancelsCleanlyWithNoLateReply() {
        val control = BrowserControl()
        val browser = settledBrowser(control, InertPort())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        var finishRespawn: ((Boolean) -> Unit)? = null
        val hooks = ScriptedHooks().apply {
            evalHandler = { _, _, done -> done(EvalOutcome.Failed("renderer_unresponsive", "Bridge dead")) }
            respawnHandler = { done -> finishRespawn = done }
        }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"document.title\"}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.respawnCalls)
        assertNotNull(finishRespawn)
        driver.close()
        finishRespawn?.invoke(true)
        drainMain()
        assertTrue("late recovery must not emit replies after close", replies.isEmpty())
    }

    @Test fun topStatusBarAndCloseButtonAreRemovedFromBrowserChrome() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val browser = ManualBrowser(BrowserControl(), InertPort())
        val chrome = BrowserChrome(activity, browser)
        activity.setContentView(chrome)
        val closeButton = chrome.walk().filterIsInstance<ImageButton>()
            .firstOrNull { it.contentDescription == activity.getString(R.string.close_browser) }
        assertNull("top bar close button must be removed", closeButton)
        val moreButton = chrome.walk().filterIsInstance<ImageButton>()
            .firstOrNull { it.contentDescription == activity.getString(R.string.more) && it.visibility == View.VISIBLE }
        assertNotNull("3-dot menu button must stay visible", moreButton)
        val visibleNewTabHeader = chrome.walk().filterIsInstance<TextView>()
            .any { it.visibility == View.VISIBLE && it.text.toString() == activity.getString(R.string.new_tab) }
        assertFalse("permanent 'New tab' status header must be removed", visibleNewTabHeader)
    }
}

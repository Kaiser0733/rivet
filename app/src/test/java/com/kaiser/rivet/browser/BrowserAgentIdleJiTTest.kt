package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserAgentIdleJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var page: Page
    private val address = "https://example.test/runs/17/logs"

    private inner class Page : WebView(app) {
        var clears = 0
        var scrolls = 0
        var holdRead = false
        override fun getUrl() = address
        override fun loadUrl(url: String) = error("The idle clock must not navigate")
        override fun reload() = Unit
        override fun clearCache(includeDiskFiles: Boolean) { clears++ }
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (holdRead && "outerHTML" in script) return
            if ("window.scrollBy(" in script) scrolls++
            val reply = when {
                "outerHTML" in script -> "<article><p>${"step 47: active ".repeat(12)}</p></article>"
                "document.body.innerText" in script -> "step 47: active"
                else -> "[]"
            }
            callback?.onReceiveValue(JSONObject.quote(reply))
        }
    }

    private fun available(mib: Long) {
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = mib shl 20 })
    }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        available(1024)
        session = BrowserSession(app, null)
        session.userOpen()
        page = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            webViewClient.onPageFinished(this, address)
        }
        runBlocking { session.awaitPendingWorkForTest() }
        session.beginAgentRun("chat", "one")
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private suspend fun tool(name: String, owner: String = "one") {
        val tools = BrowserTools(session, app, null, null, owner)
        val result = tools.prepare(AgentToolCall("call", name, "{}"))!!.execute()
        assertFalse(result.content, result.error)
        if (name == "browser_read") assertTrue(result.content, "step 47" in result.content)
    }

    @Test fun readingAnExistingTabHoldsItAcrossIdleThenReleasesIt() = runTest {
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS - 1)
        tool("browser_read")
        advanceTimeBy(2 * BrowserIdleTimer.IDLE_MS)
        assertTrue("A live browser task lost its page", session.state.value.pageReady)
        tool("browser_read")
        session.endAgentRun("one")
        advanceTimeBy(BrowserIdleTimer.IDLE_MS - 1)
        assertTrue(session.state.value.pageReady)
        advanceTimeBy(1)
        runCurrent()
        assertTrue("Idle clock did not resume after completion", session.state.value.teardownRequested)
    }

    @Test fun homeAndLateForegroundDoNotRetireAnActiveTask() = runTest {
        tool("browser_read")
        session.onAppBackground()
        // Simulate Android suspending the delayed callback beyond its deadline.
        val field = BrowserSession::class.java.getDeclaredField("idleArming").apply { isAccessible = true }
        (field.get(session) as BrowserIdleArming).armUntil(System.currentTimeMillis() - 1)
        session.onAppForeground()
        assertTrue(session.state.value.pageReady)
        session.onAppBackground()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertTrue(session.state.value.pageReady)
        session.endAgentRun("one")
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse(session.state.value.pageReady)
    }

    @Test fun cancellingAReadAcrossTheDeadlineReleasesItsTemporaryHold() = runTest {
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS - 100)
        page.holdRead = true
        val tools = BrowserTools(session, app, null, null, "one")
        val read = async(start = CoroutineStart.UNDISPATCHED) {
            tools.prepare(AgentToolCall("pending", "browser_read", "{}"))!!.execute()
        }
        advanceTimeBy(101)
        assertTrue(session.state.value.pageReady)
        assertFalse(read.isCompleted)
        read.cancelAndJoin()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse(session.state.value.pageReady)
    }

    @Test fun homeCannotGrantAnUnrelatedTurnASecondIdlePeriod() = runTest {
        session.close()
        val field = BrowserSession::class.java.getDeclaredField("idleArming").apply { isAccessible = true }
        (field.get(session) as BrowserIdleArming).armUntil(System.currentTimeMillis() - 1)
        session.onAppBackground()
        runCurrent()
        assertFalse(session.state.value.pageReady)
    }

    @Test fun statusAloneCannotKeepAManualTabAlive() = runTest {
        tool("browser_status")
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse(session.state.value.pageReady)
    }

    private suspend fun assertScrollRefusedWhileUserDrives(owner: String) {
        val tools = BrowserTools(session, app, null, null, owner)
        val result = tools.prepare(AgentToolCall("blocked", "browser_scroll", "{}"))!!.execute()
        assertFalse(result.content, result.error)
        assertEquals("browser_user_driving", JSONObject(result.content).optString("state"))
        assertEquals("Only the earlier scroll should reach the page", 1, page.scrolls)
    }

    @Test fun aRefusedToolCannotAcquireAKeepAlive() = runTest {
        tool("browser_scroll")
        session.takeControl()
        session.beginAgentRun("same chat", "two")
        assertScrollRefusedWhileUserDrives("two")
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse("A tool refused during takeover kept a hidden tab alive", session.state.value.pageReady)
    }

    @Test fun aRefusedToolDoesNotRevokeAnExistingKeepAlive() = runTest {
        tool("browser_scroll")
        session.takeControl()
        assertScrollRefusedWhileUserDrives("one")
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertTrue(session.state.value.pageReady)
        session.endAgentRun("one")
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse(session.state.value.pageReady)
    }

    @Test fun aLateToolCannotLeaseTheReplacementRun() = runTest {
        tool("browser_read")
        session.close()
        session.beginAgentRun("other", "two")
        val stale = BrowserTools(session, app, null, null, "one")
        val result = stale.prepare(AgentToolCall("late", "browser_read", "{}"))!!.execute()
        // Recovery rejects the revoked owner. The pre-recovery path can still read, but neither
        // outcome may acquire an idle hold for the replacement run.
        if (result.error) {
            assertEquals("browser_page_changed", JSONObject(result.content).optString("error"))
        } else {
            assertTrue(result.content, "step 47" in result.content)
        }
        assertTrue(session.state.value.pageReady)
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertFalse(session.state.value.pageReady)
    }

    @Test fun staleCleanupCannotReleaseTheNewOwnerButExplicitCloseCan() = runTest {
        session.beginAgentRun("other", "two")
        tool("browser_read", "two")
        session.close()
        session.endAgentRun("one")
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        assertTrue(session.state.value.pageReady)
        tool("browser_close", "two")
        assertTrue(session.state.value.teardownRequested)
    }

    @Test fun homeIsNotAMemoryWarningButRealPressureStillSheds() = runTest {
        tool("browser_read")
        available(550)
        session.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(BrowserTier.ReaderFirst, session.state.value.tier)
        assertEquals("Home cleared the app-wide WebView cache", 0, page.clears)
        assertFalse(session.state.value.teardownRequested)
        session.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(1, page.clears)
        assertTrue(session.state.value.teardownRequested)
    }

    @Test fun trimmingWhileDetachingDoesNotTouchTheOldWebView() = runTest {
        session.endSession()
        assertTrue(session.state.value.teardownRequested)
        session.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(0, page.clears)
    }

    @Test fun aRealBudgetRefusalWinsEvenOnHome() = runTest {
        tool("browser_read")
        session.close()
        available(490)
        session.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(BrowserTier.NoRenderer, session.state.value.tier)
        assertTrue(session.state.value.teardownRequested)
    }
}

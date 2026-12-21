package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class BrowserOwnershipReliabilityJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var page: Page
    private lateinit var tools: BrowserTools
    private val url = "https://example.test/page"
    private val nextUrl = "https://example.test/next"

    private inner class Page : WebView(app) {
        var location: String? = null
        var hold = false
        var reloads = 0
        var reloadFinishes = true
        var forwardCount = 0
        var stops = 0
        val loads = mutableListOf<String>()

        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageStarted(this, url, null)
            if (hold) return
            webViewClient.onPageFinished(this, url)
        }

        override fun reload() {
            reloads++
            if (reloadFinishes && location != null) {
                webViewClient.onPageStarted(this, location, null)
                webViewClient.onPageFinished(this, location)
            }
        }

        override fun canGoForward(): Boolean = forwardCount == 0
        override fun goForward() {
            forwardCount++
            location = nextUrl
            webViewClient.onPageStarted(this, nextUrl, null)
            webViewClient.onPageFinished(this, nextUrl)
        }

        override fun stopLoading() { stops++ }
        override fun getUrl() = location
        override fun getTitle() = "Ownership"

        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    @Before fun start() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        session.beginAgentRun("chat", "run")
        tools = BrowserTools(session, app, null, null, "run")
        page = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
        }
    }

    @After fun finish() {
        session.endSession()
        session.onRendererReleased(page) { session.releaseRenderer(page) }
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private suspend fun openAgentPage() {
        val opened = tools.prepare(AgentToolCall("open", "browser_open",
            """{"url":"$url","mode":"visual"}"""))!!.execute()
        assertFalse(opened.content, opened.error)
        assertTrue(session.takeControl())
        assertEquals(BrowserDriving.User, session.state.value.driving)
    }

    @Test fun reloadAndForwardWorkForTheDrivingUser() = runTest {
        openAgentPage()
        val reloaded = runCatching { session.reload() }
        assertTrue(reloaded.exceptionOrNull()?.message, reloaded.isSuccess)
        assertEquals(1, page.reloads)
        assertEquals(BrowserDriving.User, session.state.value.driving)

        val forward = runCatching { session.forward() }
        assertTrue(forward.exceptionOrNull()?.message, forward.isSuccess)
        assertEquals(1, page.forwardCount)
        assertEquals(nextUrl, page.location)
    }

    @Test fun humanInputRefreshesTheControlTimeout() = runTest {
        openAgentPage()
        advanceTimeBy(20_000)
        session.onHumanPageInput(page)
        advanceTimeBy(20_000)
        assertEquals(BrowserDriving.User, session.state.value.driving)
    }

    @Test fun takeControlAbortsTheAgentsInFlightNavigation() = runTest {
        page.hold = true
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            tools.prepare(AgentToolCall("open", "browser_open",
                """{"url":"$url","mode":"visual"}"""))!!.execute()
        }
        runCurrent()
        assertTrue(session.takeControl())
        val paused = opening.await()
        val payload = JSONObject(paused.content)
        assertEquals("browser_user_driving", payload.optString("state"))
        assertTrue("in-flight navigation was not stopped", page.stops > 0)
        assertEquals(BrowserDriving.User, session.state.value.driving)
    }
}

package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.ActionDispatch
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.markActionDispatched
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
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
class RendererStartRetryJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private val url = "https://example.test/retry-page"

    private inner class Page : WebView(app) {
        val loads = mutableListOf<String>()
        var location: String? = null
        var failMeasure = false
        var destroyed = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (failMeasure) throw IllegalStateException("fixture measure failure")
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun destroy() {
            destroyed = true
            super.destroy()
        }

        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }

        override fun getUrl(): String? = location
        override fun getTitle(): String = "Retry page"
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":2,"canvas":false}"""))
        }
    }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        session.beginAgentRun("chat", "run")
        tools = BrowserTools(session, app, null, null, "run")
    }

    @After fun finish() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private fun installHeadlessFactory(factory: (Context) -> WebView) {
        BrowserSession::class.java.getDeclaredField("headlessRendererFactory").apply {
            isAccessible = true
            set(session, factory)
        }
    }

    private suspend fun call(name: String, args: String = "{}"): JSONObject =
        JSONObject(tools.prepare(AgentToolCall("call", name, args))!!.execute().content)

    private fun TestScope.settle(opening: Deferred<*>) {
        repeat(4) {
            advanceTimeBy(600)
            runCurrent()
            if (opening.isCompleted) return
        }
        if (!opening.isCompleted) {
            advanceTimeBy(9_000)
            runCurrent()
        }
    }

    @Test fun aStartFailureRetriesOnceWithAFreshRendererAndProceeds() = runTest {
        val views = mutableListOf<Page>()
        installHeadlessFactory {
            Page().apply {
                failMeasure = views.isEmpty()
                right = 800
                bottom = 1200
            }.also { views += it }
        }
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            call("browser_open", """{"url":"$url","mode":"visual"}""")
        }
        settle(opening)
        val result = opening.await()
        assertFalse(result.toString(), result.has("error"))
        assertEquals(2, views.size)
        assertNotSame(views[0], views[1])
        assertTrue("the failed renderer must not be used", views[0].loads.isEmpty())
        assertTrue("the failed renderer must be destroyed", views[0].destroyed)
        assertEquals(listOf(url), views[1].loads)
        assertTrue(session.state.value.rendererVisible)
        assertTrue(session.state.value.pageReady)
        assertNull(session.state.value.error)
        assertNull(session.state.value.chatBrowserError)
        assertFalse(session.state.value.chatBrowserWorking)
    }

    @Test fun twoStartFailuresSurfaceTheSameRendererUnavailableError() = runTest {
        var calls = 0
        installHeadlessFactory {
            calls++
            throw IllegalStateException("fixture provider not ready")
        }
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            call("browser_open", """{"url":"$url","mode":"visual"}""")
        }
        settle(opening)
        val result = opening.await()
        assertEquals("browser_renderer_unavailable", result.getString("error"))
        assertEquals("The page renderer could not start. Check the system WebView provider, then reopen the page or use reader mode.",
            result.getString("detail"))
        assertEquals(AgentToolError.action("browser_renderer_unavailable"), result.getString("required_action"))
        assertEquals(url, result.getString("url"))
        val keys = mutableSetOf<String>()
        result.keys().forEach { keys += it }
        assertEquals(setOf("error", "detail", "url", "title", "required_action"), keys)
        assertEquals(2, calls)
        assertEquals("The browser view isn't available right now.", session.state.value.chatBrowserError)
        assertEquals(url, session.state.value.chatBrowserRetryUrl)
        assertFalse(session.state.value.chatBrowserWorking)
        assertFalse(session.state.value.rendererVisible)
    }

    @Test fun anOutOfMemoryStartFailureRetriesOnceThenKeepsItsOwnDiagnosis() = runTest {
        var calls = 0
        installHeadlessFactory {
            calls++
            throw OutOfMemoryError("fixture")
        }
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            call("browser_open", """{"url":"$url","mode":"visual"}""")
        }
        settle(opening)
        val result = opening.await()
        assertEquals("browser_renderer_oom", result.getString("error"))
        assertEquals("Rivet ran out of memory starting the page view. Close an unused app and reopen the page. Reader mode can fetch public text.",
            result.getString("detail"))
        assertEquals(2, calls)
        assertEquals("Rivet ran out of memory opening the page. Close an unused app, then reopen the page.",
            session.state.value.chatBrowserError)
    }

    @Test fun aDispatchedActionIsNotRetriedWhenTheRendererFailsToStart() = runTest {
        var calls = 0
        installHeadlessFactory {
            calls++
            if (calls == 1) throw IllegalStateException("fixture provider not ready")
            Page().apply {
                right = 800
                bottom = 1200
            }
        }
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            withContext(ActionDispatch { null }) {
                markActionDispatched()
                runCatching { session.openVisual(url, userInitiated = false) }.exceptionOrNull()
            }
        }
        settle(opening)
        val failure = opening.await()
        assertEquals("browser_renderer_unavailable", (failure as? BrowserFailure)?.code)
        assertEquals(1, calls)
        assertFalse(session.state.value.rendererVisible)
    }
}

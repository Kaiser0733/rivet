package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class KidRendererJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private val url = "https://example.test/jobs/live"

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        availableMemory(1024)
        session = BrowserSession(app, null)
        session.beginAgentRun("job")
        tools = BrowserTools(session)
    }

    @After fun finish() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private fun availableMemory(mib: Long) {
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = mib shl 20 })
    }

    private suspend fun tool(name: String, args: JSONObject = JSONObject()): JSONObject =
        JSONObject(tools.prepare(AgentToolCall("call", name, args.toString()))!!.execute().content)

    private suspend fun open(address: String = url) = tool("browser_open", JSONObject().put("mode", "visual").put("url", address))

    @Test fun refusedColdOpenIsNotAHealthyReaderOrAWebpageError() = runTest {
        availableMemory(490)
        val blocked = open()
        assertEquals("browser_renderer_blocked", blocked.getString("error"))
        val status = tool("browser_status")
        assertFalse("No page ever loaded: " + status, status.getBoolean("healthy"))
        assertFalse(status.getBoolean("alive"))
        assertFalse(status.getBoolean("page_ready"))
        assertEquals("none", status.getString("mode"))
        assertEquals(url, status.getString("url"))
        assertTrue(blocked.getString("detail").contains("close", ignoreCase = true))
        assertEquals(40, status.getInt("cap_mb"))
    }

    @Test fun diagnosticsSeparateRivetResidencyFromSystemHeadroomAndUnknownRenderer() = runTest {
        availableMemory(490)
        session.memoryProbe = BrowserMemoryProbe(ownPss = { 177L shl 20 }, rendererPss = { 92L shl 20 })
        open()
        val m = tool("browser_status").getJSONObject("memory")
        assertEquals(490, m.getInt("system_available_mib"))
        assertEquals(177, m.getInt("rivet_process_pss_mib"))
        // A same-UID worker (e.g. Python) is not proof that these bytes belong to Chromium.
        assertTrue(m.has("renderer_pss_mib") && m.isNull("renderer_pss_mib"))
    }

    @Test fun observedCostRefusalDoesNotBlameAvailableRam() = runTest {
        app.getSharedPreferences("browser_memory", 0).edit().putInt("limit_mb", 250).commit()
        session.refreshBudget(ownGrowthBytes = 265L shl 20)
        val failure = open()
        assertEquals("browser_renderer_blocked", failure.getString("error"))
        val detail = failure.getString("detail")
        assertTrue(detail, detail.contains("265") && detail.contains("250") && detail.contains("estimate", true))
        assertFalse(detail, detail.contains("250MB is available"))
    }

    private class CountingPage(app: Application) : WebView(app) {
        var loads = 0
        var reloads = 0
        var holdLoad = false
        override fun reload() { reloads++ }
        var location: String? = null
        var afterLoad: () -> Unit = {}
        override fun loadUrl(url: String) {
            loads++
            location = url
            if (!holdLoad) webViewClient.onPageFinished(this, url)
            afterLoad()
        }
        override fun getUrl() = location
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    private fun attachCountingPage() = CountingPage(app).also { view ->
        view.layout(0, 0, 800, 1200)
        session.attach(view)
        view.right = 800
        view.bottom = 1200
    }

    @Test fun hiddenPageIsNotReloadedWhenPressureTearsDownItsRenderer() = runTest {
        val view = attachCountingPage().apply { holdLoad = true }
        val loading = async(start = CoroutineStart.UNDISPATCHED) { open() }
        assertEquals(1, view.loads)
        availableMemory(490)
        session.refreshBudget()
        val failure = loading.await()
        assertEquals("a load was replayed immediately before teardown", 0, view.reloads)
        assertEquals("browser_renderer_blocked", failure.optString("error"))
        assertTrue(failure.getString("detail").contains("inspect", true))
        assertEquals(url, session.state.value.url)
        assertEquals("job", session.state.value.watchSessionId)
        session.onRendererReleased(view) { null }
    }

    @Test fun strictDietStillAppliesAndTheExistingLoopbackExemptionDoesNotChange() = runTest {
        val view = attachCountingPage()
        assertFalse(open().has("error"))
        // Drive a single refresh; the Unconfined test Main is not the Android UI thread.
        session.awaitPendingWorkForTest()
        availableMemory(600)
        session.refreshBudget()
        assertEquals(BrowserTier.StrictDiet, session.state.value.tier)
        assertEquals("A diet change must not repeat a navigation", 0, view.reloads)
        assertEquals("image/png", view.webViewClient.shouldInterceptRequest(view, imageRequest())?.mimeType)
        val preview = "http://127.0.0.1:9000/fixture"
        assertFalse(open(preview).has("error"))
        session.awaitPendingWorkForTest()
        availableMemory(490)
        session.refreshBudget()
        assertEquals(BrowserTier.Normal, session.state.value.tier)
        assertFalse(session.state.value.teardownRequested)
        assertEquals(0, view.reloads)
        assertNull(view.webViewClient.shouldInterceptRequest(view, imageRequest()))
    }

    private fun imageRequest() = object : WebResourceRequest {
        override fun getUrl() = Uri.parse("https://example.test/chart.png")
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = mapOf("Accept" to "image/png")
    }

    @Test fun recoveryAfterFreeingMemoryReopensTheSameUrlOnce() = runTest {
        availableMemory(490)
        assertEquals("browser_renderer_blocked", open().getString("error"))
        availableMemory(1024)
        val view = attachCountingPage()
        assertFalse(open().has("error"))
        val status = tool("browser_status")
        assertTrue(status.getBoolean("alive") && status.getBoolean("page_ready"))
        assertEquals(url, status.getString("url"))
        assertEquals("job", session.state.value.watchSessionId)
        assertEquals(1, view.loads)
    }

    @Test fun aDeathDuringTheMemorySampleCannotReturnAnAliveRenderer() = runTest {
        val view = attachCountingPage()
        session.awaitPendingWorkForTest()
        val sampling = CountDownLatch(1)
        val resume = CountDownLatch(1)
        session.memoryProbe = BrowserMemoryProbe(ownPss = {
            sampling.countDown()
            check(resume.await(3, TimeUnit.SECONDS))
            177L shl 20
        })
        val reading = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_status") }
        try {
            if (!reading.isCompleted) assertTrue(sampling.await(3, TimeUnit.SECONDS))
            view.webViewClient.onRenderProcessGone(view, null)
        } finally {
            resume.countDown()
        }
        assertFalse("Renderer died before status returned", reading.await().getBoolean("alive"))
        session.onRendererReleased(view) { null }
    }

    @Test fun statusDoesNotConsumeAnUnreportedRendererKillOrReissueTheAction() = runTest {
        val view = attachCountingPage()
        assertFalse(open().has("error"))
        val gone = object : RenderProcessGoneDetail() {
            override fun didCrash() = false
            override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_BOUND
        }
        view.webViewClient.onRenderProcessGone(view, gone)
        session.onRendererReleased(view) { null }
        repeat(2) {
            val status = tool("browser_status")
            assertFalse(status.getBoolean("alive"))
            assertFalse(status.getBoolean("healthy"))
            assertEquals(url, status.getString("url"))
        }
        val refused = tool("browser_click", JSONObject().put("selector", "#submit"))
        assertEquals("browser_renderer_died", refused.optString("error"))
        val detail = refused.getString("detail")
        assertTrue(detail, detail.contains("killed", true) && detail.contains("inspect", true))
        assertEquals("a status read or rejected click reloaded the page", 1, view.loads)
        assertEquals("job", session.state.value.watchSessionId)
    }

    @Test fun crashInFlightIsNotCalledLowMemoryOrRetried() = runTest {
        val view = CountingPage(app).apply {
            layout(0, 0, 800, 1200)
            afterLoad = {
                val detail = object : RenderProcessGoneDetail() {
                    override fun didCrash() = true
                    override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_BOUND
                }
                webViewClient.onRenderProcessGone(this, detail)
            }
        }
        session.attach(view)
        view.right = 800
        view.bottom = 1200
        val error = open()
        assertEquals("browser_renderer_died", error.optString("error"))
        assertTrue(error.toString(), error.getString("detail").contains("crashed", true))
        assertFalse(error.getString("detail").contains("memory", true))
        assertEquals(1, view.loads)
    }
}

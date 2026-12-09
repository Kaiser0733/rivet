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
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
class BrowserEngineRegressionTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        tools = BrowserTools(session)
        session.beginAgentRun("test")
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private inner class PageView : WebView(app) {
        var loads = 0
        var stops = 0
        var location: String? = null
        var hangJs = false
        var onLoad: (String) -> Unit = { url -> webViewClient.onPageFinished(this, url) }
        override fun loadUrl(url: String) {
            loads++
            location = url
            onLoad(url)
        }
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Test page"
        override fun stopLoading() { stops++ }
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (!hangJs) callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    private fun attach(): PageView = PageView().apply {
        layout(0, 0, 800, 1200)
        session.attach(this)
        right = 800
        bottom = 1200
    }

    @Test fun paintWatchdogSamplesASmallFrameButUserScreenshotKeepsTheViewport() = runTest {
        val view = attach()
        view.loadUrl("https://example.test/paint")
        val probe = session.paintCapture(view)!!
        assertTrue("paint probe was ${probe.width}x${probe.height}", maxOf(probe.width, probe.height) <= 480)
        val shot = session.screenshot()
        assertEquals(800, shot.width)
        assertEquals(1200, shot.height)
    }
}

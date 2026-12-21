package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.net.Uri
import android.webkit.TestWebResourceError
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
class BrowserRetryAfterLoadFailureJiTTest {
    private lateinit var session: BrowserSession
    private lateinit var view: Page
    private val url = "https://example.test/retry"

    private inner class Page : WebView(app()) {
        var location: String? = null
        var fail = true
        var loads = 0

        override fun loadUrl(url: String) {
            loads++
            location = url
            webViewClient.onPageStarted(this, url, null)
            if (fail) {
                webViewClient.onReceivedError(this, request(url),
                    TestWebResourceError(WebViewClient.ERROR_CONNECT, "ERR_CONNECTION_REFUSED"))
            } else {
                webViewClient.onPageFinished(this, url)
            }
        }

        override fun getUrl() = location
        override fun getTitle() = "Retry"

        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    private fun app(): Application = RuntimeEnvironment.getApplication()

    private fun request(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = app()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        view = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
        }
    }

    @After fun finish() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    @Test fun retryingAFailedSameUrlIssuesAFreshLoadInsteadOfReportingSuccess() = runBlocking {
        val first = runCatching { session.openVisual(url, userInitiated = true) }.exceptionOrNull()
        assertTrue("first load must fail", first is BrowserFailure)
        assertEquals("browser_load_failed", (first as BrowserFailure).code)
        assertEquals(1, view.loads)

        view.fail = false
        val retry = session.openVisual(url, userInitiated = true)
        assertEquals(url, retry.url)
        assertEquals("retry must issue a new load", 2, view.loads)
        assertTrue(session.state.value.pageReady)
    }
}

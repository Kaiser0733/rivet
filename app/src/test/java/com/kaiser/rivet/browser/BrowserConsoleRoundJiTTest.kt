package com.kaiser.rivet.browser

import android.app.Application
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.TestWebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserConsoleRoundJiTTest {
    private lateinit var app: Application
    private var activeSession: BrowserSession? = null

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
    }

    @After fun tearDown() {
        activeSession?.let { active ->
            runBlocking { active.awaitPendingWorkForTest() }
            active.endSession()
            runBlocking { active.awaitPendingWorkForTest() }
        }
        Dispatchers.resetMain()
    }

    private fun request(url: String, main: Boolean = false) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun http404(webView: WebView, url: String) {
        webView.webViewClient.onReceivedHttpError(webView, request(url),
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream(ByteArray(0))))
    }

    @Test fun webGlWarningsBecomeErrorsAndFirstShaderErrorStaysPinned() = runBlocking {
        val session = BrowserSession(app, models = null).also { activeSession = it }
        val webView = WebView(app)
        session.attach(webView)
        session.beginAgentRun("console")
        val chrome = webView.webChromeClient!!
        val first = "WebGL: INVALID_OPERATION: bindTexture: texture is not renderable"
        assertFalse(chrome.onConsoleMessage(ConsoleMessage(first,
            "http://127.0.0.1:45179/game.js", 42, ConsoleMessage.MessageLevel.WARNING)))
        val one = session.console("all", 0, 50, clear = false)
        assertEquals(1, one.result.entries.size)
        assertEquals(BrowserConsoleLevel.Error, one.result.entries.single().level)
        assertEquals(1, one.result.errorCount)
        assertEquals(first, one.shader.firstError)
        val second = "Rivet WebGL: shader compile failed: ERROR: redefinition of 'vViewPosition'"
        chrome.onConsoleMessage(ConsoleMessage(second,
            "http://127.0.0.1:45179/game.js", 7, ConsoleMessage.MessageLevel.ERROR))
        val two = session.console("all", 0, 50, clear = false)
        assertEquals(2, two.result.errorCount)
        assertEquals(2, two.result.entries.size)
        assertEquals("the first shader error stays pinned", first, two.shader.firstError)
        assertTrue(two.shader.errors.contains(second))
        assertEquals(1, two.shader.compileErrors)
        val result = BrowserTools(session)
            .prepare(AgentToolCall("c", "browser_console", "{}"))!!.execute()
        assertFalse(result.content, result.error)
        val json = JSONObject(result.content)
        assertEquals(2, json.getInt("error_count"))
        assertEquals(first, json.getJSONObject("shader_diagnostics").getString("first_error"))
        assertEquals(first, json.getString("first_shader_error"))
        assertEquals(1, json.getJSONObject("shader_diagnostics").getInt("compile_errors"))
    }

    @Test fun favicon404AndFaviconConsoleNoiseAreSuppressed() {
        val session = BrowserSession(app, models = null).also { activeSession = it }
        val webView = WebView(app)
        session.attach(webView)
        http404(webView, "http://127.0.0.1:45179/favicon.ico")
        http404(webView, "http://127.0.0.1:45179/favicon-32x32.png?v=1")
        webView.webViewClient.onReceivedError(webView,
            request("http://127.0.0.1:45179/favicon.ico"),
            TestWebResourceError(android.webkit.WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, "favicon failed"))
        assertTrue(session.console("all", 0, 50, clear = false).result.entries.isEmpty())
        assertEquals(0, session.console("all", 0, 50, clear = false).result.errorCount)
        http404(webView, "http://127.0.0.1:45179/missing.js")
        val afterScript = session.console("all", 0, 50, clear = false)
        assertEquals(1, afterScript.result.entries.size)
        assertEquals(BrowserConsoleLevel.NetworkError, afterScript.result.entries.single().level)
        session.console("all", 0, 50, clear = true)
        val chrome = webView.webChromeClient!!
        chrome.onConsoleMessage(ConsoleMessage("Failed to load resource: the server responded with a status of 404 (Not Found)",
            "http://127.0.0.1:45179/favicon.ico", 0, ConsoleMessage.MessageLevel.ERROR))
        assertTrue(session.console("all", 0, 50, clear = false).result.entries.isEmpty())
        chrome.onConsoleMessage(ConsoleMessage("Uncaught TypeError: real", "game.js", 3,
            ConsoleMessage.MessageLevel.ERROR))
        assertEquals(1, session.console("all", 0, 50, clear = false).result.entries.size)
    }

    @Test fun consoleStateDoesNotLeakAcrossPageNavigations() {
        val session = BrowserSession(app, models = null).also { activeSession = it }
        val webView = WebView(app)
        session.attach(webView)
        val chrome = webView.webChromeClient!!
        chrome.onConsoleMessage(ConsoleMessage("page A error", "a.js", 1, ConsoleMessage.MessageLevel.ERROR))
        val before = session.console("all", 0, 50, clear = false)
        assertEquals(1, before.result.entries.size)
        assertEquals(1, before.result.errorCount)
        webView.webViewClient.onPageStarted(webView, "https://example.test/page-b", null)
        val afterNav = session.console("all", 0, 50, clear = false)
        assertTrue("old page console entries must be gone", afterNav.result.entries.isEmpty())
        assertEquals(0, afterNav.result.errorCount)
        assertTrue(afterNav.page > before.page)
        chrome.onConsoleMessage(ConsoleMessage("page B log", "b.js", 2, ConsoleMessage.MessageLevel.LOG))
        val pageB = session.console("all", 0, 50, clear = false)
        assertEquals(1, pageB.result.entries.size)
        assertEquals("page B log", pageB.result.entries.single().message)
        val fromOldCursor = session.console("all", before.result.nextSinceId, 50, clear = false)
        assertEquals(1, fromOldCursor.result.entries.size)
        assertEquals("page B log", fromOldCursor.result.entries.single().message)
    }
}

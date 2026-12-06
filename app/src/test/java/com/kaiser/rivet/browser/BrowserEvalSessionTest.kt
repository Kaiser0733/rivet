package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserEvalSessionTest {
    private var session: BrowserSession? = null

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() {
        runBlocking { session?.awaitPendingWorkForTest() }
        session = null
        Dispatchers.resetMain()
    }

    private fun newSession(app: Application): BrowserSession =
        BrowserSession(app, models = null).also { session = it }

    private fun readySession(
        url: String = "http://127.0.0.1:45179/",
        renderer: ((Application) -> WebView)? = null,
    ): Pair<BrowserSession, WebView> {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = newSession(app)
        val view = renderer?.invoke(app) ?: WebView(app)
        view.layout(0, 0, 720, 1480)
        session.attach(view)
        // width/height are frame fields; pin them after attach, as the paint test does.
        view.right = 720
        view.bottom = 1480
        view.webViewClient.onPageFinished(view, url)
        session.rendererLayoutTimeoutMs = 100
        session.loadInteraction = { }
        return session to view
    }

    @Test fun repeatReadsAndFindReuseExtractionUntilNavigation() = runTest {
        var extractions = 0
        val url = "http://127.0.0.1:45179/"
        val text = "first page of the article ".repeat(600) + "needle"
        val (session, view) = readySession(url) { app ->
            object : WebView(app) {
                override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                    val value = when {
                        "outerHTML" in script -> {
                            extractions++
                            JSONObject.quote("<html><body><article><p>$text</p></article></body></html>")
                        }
                        "a,button,input" in script -> "[]"
                        else -> "null"
                    }
                    callback?.onReceiveValue(value)
                }
            }
        }
        assertEquals(0, session.read(0).chunk)
        assertEquals(1, session.read(1).chunk)
        assertTrue(session.find("needle").isNotEmpty())
        assertEquals(1, extractions)

        view.webViewClient.onPageStarted(view, url, null)
        view.webViewClient.onPageFinished(view, url)
        session.read(0)
        assertEquals(2, extractions)
    }

    @Test fun evalReturnsBoundedSuccessAndOrigin() = runTest {
        val (session, _) = readySession()
        session.evalScript = { _, _ -> JSONObject.quote("""{"ok":true,"type":"number","value":42}""") }
        val result = session.eval("42", expectedOrigin = "http://127.0.0.1:45179")
        assertTrue(result.content.contains("\"ok\":true"))
        assertTrue(result.content.contains("\"value\":42"))
        assertEquals("http://127.0.0.1:45179", result.origin)
    }

    @Test fun evalTimeoutAndExpectedOriginMismatchAreNamed() = runTest {
        val (session, _) = readySession()
        session.evalScript = { _, _ -> delay(300); "{}" }
        val timeout = runCatching { session.eval("slow", timeoutMs = 100) }.exceptionOrNull()
        assertTrue(timeout is BrowserFailure)
        assertEquals("browser_eval_timeout", (timeout as BrowserFailure).code)
        assertTrue(timeout.message.contains("browser_reset(reopen=true)"))

        session.evalScript = { _, _ -> """{"ok":true,"value":"x"}""" }
        val mismatch = runCatching {
            session.eval("x", expectedOrigin = "http://127.0.0.1:9999")
        }.exceptionOrNull()
        assertTrue(mismatch is BrowserFailure)
        assertEquals("browser_origin_mismatch", (mismatch as BrowserFailure).code)
    }

    @Test fun evalRefusesAnIdentityHandoff() = runTest {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = newSession(app)
        session.openText("https://accounts.google.com/signin")
        val failure = runCatching { session.eval("1") }.exceptionOrNull()
        assertTrue(failure is BrowserFailure)
        assertEquals("browser_handoff", (failure as BrowserFailure).code)
    }
}

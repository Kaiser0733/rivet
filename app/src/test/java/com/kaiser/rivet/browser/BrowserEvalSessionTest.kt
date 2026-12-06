package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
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

    private fun readerSession(
        url: String = "http://127.0.0.1:45179/",
        onExtract: () -> Unit = {},
    ): Pair<BrowserSession, WebView> {
        val text = "first page of the article ".repeat(600) + "needle"
        return readySession(url) { app ->
            object : WebView(app) {
                override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                    val value = when {
                        "outerHTML" in script -> {
                            onExtract()
                            JSONObject.quote("<html><body><article><p>$text</p></article></body></html>")
                        }
                        "a,button,input" in script -> "[]"
                        else -> "null"
                    }
                    callback?.onReceiveValue(value)
                }
            }
        }
    }

    @Test fun repeatReadsAndFindReuseExtractionUntilNavigation() = runTest {
        var extractions = 0
        val url = "http://127.0.0.1:45179/"
        val (session, view) = readerSession(url) { extractions++ }
        assertEquals(0, session.read(0).chunk)
        assertEquals(1, session.read(1).chunk)
        assertTrue(session.find("needle").isNotEmpty())
        assertEquals(1, extractions)

        view.webViewClient.onPageStarted(view, url, null)
        view.webViewClient.onPageFinished(view, url)
        session.read(0)
        assertEquals(2, extractions)

        val evaluate = session.evalScript
        session.evalScript = { target, script ->
            if ("__fn.call" in script) JSONObject.quote("""{"ok":true,"value":1}""")
            else evaluate(target, script)
        }
        session.eval("1")
        session.read(0)
        assertEquals(3, extractions)
    }

    @Test fun readToolUsesFindOffsetAheadOfChunk() = runTest {
        val (session, _) = readerSession()
        val offset = session.find("needle").single().offset
        val call = AgentToolCall("read", "browser_read", """{"chunk":0,"offset":$offset}""")
        val result = BrowserTools(session).prepare(call)!!.execute()
        val payload = JSONObject(result.content)
        assertEquals(1, payload.getInt("chunk"))
        assertTrue(payload.getString("text").contains("needle"))
    }

    @Test fun evalReturnsBoundedSuccessAndOrigin() = runTest {
        val (session, _) = readySession()
        session.evalScript = { _, _ -> JSONObject.quote("""{"ok":true,"type":"number","value":42}""") }
        val result = session.eval("42", expectedOrigin = "http://127.0.0.1:45179")
        assertTrue(result.content.contains("\"ok\":true"))
        assertTrue(result.content.contains("\"value\":42"))
        assertEquals("http://127.0.0.1:45179", result.origin)
    }

    @Test fun browserErrorsIncludeTheCurrentPageIdentity() = runTest {
        val url = "http://127.0.0.1:45179/docs"
        val (session, _) = readySession(url) { app ->
            object : WebView(app) {
                override fun getTitle() = "Docs"
            }
        }
        val tools = BrowserTools(session)
        val mismatch = AgentToolCall("eval", "browser_eval",
            """{"expression":"1","expected_origin":"https://other.example"}""")
        val first = JSONObject(tools.prepare(mismatch)!!.execute().content)
        assertEquals("browser_origin_mismatch", first.getString("error"))
        assertEquals(url, first.optString("url"))
        assertEquals("Docs", first.optString("title"))

        session.evalScript = { _, _ -> JSONObject.quote("""{"ok":false,"name":"Error","message":"fixture"}""") }
        val thrown = AgentToolCall("eval", "browser_eval", """{"expression":"throw Error()"}""")
        val second = JSONObject(tools.prepare(thrown)!!.execute().content)
        assertEquals("browser_eval_exception", second.getString("error"))
        assertEquals(url, second.optString("url"))
        assertEquals("Docs", second.optString("title"))
    }

    @Test fun navigationWinsOverAnUnreadableEvalCallback() = runTest {
        val start = "http://127.0.0.1:45179/docs"
        val destination = "https://other.example/"
        val (session, view) = readySession(start)
        session.evalScript = { _, _ ->
            view.webViewClient.onPageFinished(view, destination)
            "null"
        }
        val call = AgentToolCall("eval", "browser_eval", """{"expression":"1"}""")
        val reply = JSONObject(BrowserTools(session).prepare(call)!!.execute().content)
        assertEquals("browser_origin_mismatch", reply.getString("error"))
        assertEquals(destination, reply.getString("url"))
        assertTrue(reply.getString("detail").contains(start))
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

    @Test fun handoffRecoveryNamesTheInterruptedToolAndLastRead() = runTest {
        val url = "http://127.0.0.1:45179/docs"
        val (session, view) = readerSession(url)
        val tools = BrowserTools(session)
        session.beginAgentRun("conversation")
        session.read(1)
        session.evalScript = { _, _ ->
            view.webViewClient.onPageStarted(view, "https://accounts.google.com/signin", null)
            JSONObject.quote("""{"ok":true,"value":1}""")
        }
        val call = AgentToolCall("eval", "browser_eval", """{"expression":"1"}""")
        val reply = JSONObject(tools.prepare(call)!!.execute().content)
        assertEquals("browser_handoff", reply.getString("error"))
        val action = reply.getString("required_action")
        assertTrue(action, action.contains("Resume browser_eval"))
        assertTrue(action, action.contains("Last read chunk 1 on $url"))
        assertTrue(action, action.contains("Browser run 1"))
    }
}

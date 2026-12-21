package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
class NoDumbingBrowserFindJiTTest {
    private var session: BrowserSession? = null

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }

    @After fun tearDown() {
        runBlocking { session?.awaitPendingWorkForTest() }
        session = null
        Dispatchers.resetMain()
    }

    @Test fun browserFindReportsTotalAndLimited() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = BrowserSession(app, models = null).also { this@NoDumbingBrowserFindJiTTest.session = it }
        val text = "needle ".repeat(12)
        val view = object : WebView(app) {
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                val value = when {
                    "outerHTML" in script -> JSONObject.quote(
                        "<html><body><article><p>$text</p></article></body></html>")
                    "a,button,input" in script -> "[]"
                    else -> "null"
                }
                callback?.onReceiveValue(value)
            }
        }
        view.layout(0, 0, 720, 1480)
        session.attach(view)
        view.right = 720
        view.bottom = 1480
        val url = "http://127.0.0.1:45179/"
        view.loadUrl(url)
        view.webViewClient.onPageFinished(view, url)
        session.rendererLayoutTimeoutMs = 100
        session.loadInteraction = { }

        val result = BrowserTools(session).prepare(
            AgentToolCall("find", "browser_find", """{"text":"needle"}"""))!!.execute()
        val json = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("12", json["total"]!!.jsonPrimitive.content)
        assertEquals("true", json["limited"]!!.jsonPrimitive.content)
        assertEquals(10, json["hits"]!!.jsonArray.size)
        assertTrue(json["next"]!!.jsonPrimitive.content.contains("first 10 of 12"))
    }
}

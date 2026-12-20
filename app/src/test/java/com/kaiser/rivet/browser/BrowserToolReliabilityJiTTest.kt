package com.kaiser.rivet.browser

import android.app.ActivityManager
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
class BrowserToolReliabilityJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private lateinit var view: Page
    private val url = "https://example.test/form"
    private var typeReply = JSONObject.quote("""{"typed":true}""")
    private var fieldEvaluations = 0

    private inner class Page : WebView(app) {
        var location: String? = null
        var scrolls = 0

        override fun loadUrl(url: String) {
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }

        override fun getUrl() = location
        override fun getTitle() = "Fixture"
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            val value = when {
                script.contains("fieldCandidates") -> {
                    fieldEvaluations++
                    typeReply
                }
                script.contains("window.scrollBy") -> {
                    scrolls++
                    JSONObject.quote("""{"y":800}""")
                }
                script.contains("outerHTML") ->
                    JSONObject.quote("<html><body><article><p>${"form ".repeat(80)}</p></article></body></html>")
                script.contains("document.querySelectorAll('*')") ->
                    JSONObject.quote("""{"nodes":4,"canvas":false}""")
                script.contains("a,button,input") -> JSONObject.quote("[]")
                else -> "null"
            }
            callback.onReceiveValue(value)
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
        view = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
        }
        val opened = call("browser_open", """{"url":"$url","mode":"visual"}""")
        assertFalse(opened.toString(), opened.has("error"))
    }

    @After fun finish() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private suspend fun call(name: String, args: String = "{}"): JSONObject {
        val result = tools.prepare(AgentToolCall("call", name, args))!!.execute()
        return JSONObject(result.content)
    }

    @Test fun typingIntoASensitiveFieldIsRefusedInsteadOfReportedAsTyped() = runBlocking {
        typeReply = JSONObject.quote("""{"error":"sensitive"}""")
        val reply = call("browser_type", """{"field":"password","text":"secret"}""")
        assertEquals("browser_sensitive_field", reply.optString("error"))
        assertTrue(reply.getString("required_action").isNotBlank())
        assertTrue(reply.getString("detail").contains("password", ignoreCase = true))
    }

    @Test fun aMissingFieldIsReportedAsNotFoundAfterOneSelectorRetry() = runBlocking {
        typeReply = JSONObject.quote("""{"error":"not_found"}""")
        val reply = call("browser_type", """{"field":"missing","text":"hello"}""")
        assertEquals("browser_target", reply.optString("error"))
        assertEquals("the selector stage must be tried once", 2, fieldEvaluations)
    }

    @Test fun nonPrimitiveArgumentsAreInvalidArgumentsNotAGenericBrowserError() = runBlocking {
        val opened = call("browser_open", """{"url":{}}""")
        assertEquals("invalid_arguments", opened.optString("error"))
        assertTrue(opened.getString("required_action").isNotBlank())
        val tapped = call("browser_tap", """{"x":[],"y":1}""")
        assertEquals("invalid_arguments", tapped.optString("error"))
    }

    @Test fun scrollRejectsUnknownDirectionAndOutOfRangeAmount() = runBlocking {
        val left = call("browser_scroll", """{"direction":"left"}""")
        assertEquals("invalid_arguments", left.optString("error"))
        val huge = call("browser_scroll", """{"direction":"down","amount":99}""")
        assertEquals("invalid_arguments", huge.optString("error"))
        assertEquals(0, view.scrolls)
        val ok = call("browser_scroll", """{"direction":"down","amount":1}""")
        assertFalse(ok.toString(), ok.has("error"))
        assertEquals(1, view.scrolls)
    }
}

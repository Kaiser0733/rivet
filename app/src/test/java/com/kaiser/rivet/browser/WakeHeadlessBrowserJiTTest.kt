package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.Context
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
class WakeHeadlessBrowserJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private val url = "https://example.org/wake-log"
    private var constructed = 0
    private var destroyed = 0

    private inner class Page(private val content: String) : WebView(app) {
        var location: String? = null
        val loads = mutableListOf<String>()

        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }

        override fun getUrl() = location
        override fun getTitle() = "Wake log"
        override fun destroy() {
            destroyed++
            super.destroy()
        }

        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            val value = when {
                script.contains("outerHTML") ->
                    JSONObject.quote("<main><article><p>${"WAKE_LOG_READY ".repeat(24)}</p></article></main>")
                script.contains("document.body.innerText") -> JSONObject.quote(content)
                script.contains("Object.defineProperty") || script.contains("return details") ->
                    JSONObject.quote("""{"found":true,"risky":false,"inForm":false,"tag":"button","description":"Refresh"}""")
                script.contains("delete el[slot]") -> "true"
                script.contains("document.querySelectorAll('*')") ->
                    JSONObject.quote("""{"nodes":8,"canvas":false}""")
                script.contains("a,button,input") -> JSONObject.quote("[]")
                else -> "null"
            }
            callback.onReceiveValue(value)
        }
    }

    private fun installHeadlessFactory() {
        val field = runCatching {
            BrowserSession::class.java.getDeclaredField("headlessRendererFactory")
        }.getOrNull() ?: return
        field.isAccessible = true
        field.set(session, { _: Context ->
            constructed++
            Page("WAKE_LOG_READY").apply {
                right = 800
                bottom = 1200
            }
        })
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

    private suspend fun call(name: String, args: String = "{}"): JSONObject {
        val result = tools.prepare(AgentToolCall("call", name, args))!!.execute()
        return JSONObject(result.content)
    }

    @Test fun aWakeVisualOpenStartsAHeadlessRendererWithoutABrowserHost() = runTest {
        installHeadlessFactory()
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            call("browser_open", """{"url":"$url","mode":"visual"}""")
        }
        advanceTimeBy(600)
        runCurrent()
        if (!opening.isCompleted) advanceTimeBy(9_000)
        runCurrent()
        val opened = opening.await()
        assertFalse(opened.toString(), opened.has("error"))
        assertTrue(opened.getBoolean("visual"))
        assertEquals(1, constructed)
        assertTrue(session.state.value.rendererVisible)
        assertTrue(session.state.value.pageReady)

        val read = call("browser_read")
        assertFalse(read.toString(), read.has("error"))
        assertTrue(read.getString("text").contains("WAKE_LOG_READY"))
        val clicked = call("browser_click", """{"selector":"#refresh"}""")
        assertFalse(clicked.toString(), clicked.has("error"))
        assertTrue(clicked.has("result"))

        session.endSession()
        runCurrent()
        assertFalse(session.state.value.rendererVisible)
        assertTrue("headless view was not released", destroyed >= 1)
    }

    @Test fun theHostTakesOverTheLoadedHeadlessPageInsteadOfReplacingIt() = runTest {
        installHeadlessFactory()
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            call("browser_open", """{"url":"$url","mode":"visual"}""")
        }
        advanceTimeBy(600)
        runCurrent()
        if (!opening.isCompleted) advanceTimeBy(9_000)
        runCurrent()
        assertFalse(opening.await().toString(), opening.isCompleted && session.state.value.error != null)

        val adopt = runCatching {
            BrowserSession::class.java.declaredMethods
                .firstOrNull { it.name.startsWith("adoptHeadlessRenderer") }
                ?.invoke(session) as? WebView
        }.getOrNull()
        assertTrue("headless page was not offered to the UI host", adopt != null)
        assertTrue(session.state.value.pageReady)
        assertEquals(1, constructed)
    }
}

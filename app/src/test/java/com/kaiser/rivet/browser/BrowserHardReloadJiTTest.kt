package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebSettings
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
class BrowserHardReloadJiTTest {
    private lateinit var app: Application
    private var activeSession: BrowserSession? = null

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        val manager = requireNotNull(app.getSystemService(ActivityManager::class.java))
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
    }

    @After fun tearDown() {
        activeSession?.let { active ->
            runBlocking { active.awaitPendingWorkForTest() }
            active.endSession()
            runBlocking { active.awaitPendingWorkForTest() }
        }
        Dispatchers.resetMain()
    }

    private inner class Page : WebView(app) {
        var location: String? = null
        val loads = mutableListOf<String>()
        var reloads = 0
        var cacheClears = 0
        var cachedScripts = false
        var cacheModeDuringLoad: Int? = null
        var cacheModeDuringReload: Int? = null
        override fun loadUrl(url: String) {
            loads += url
            location = url
            cacheModeDuringLoad = settings.cacheMode
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }
        override fun reload() {
            reloads++
            cacheModeDuringReload = settings.cacheMode
            val current = location ?: return
            webViewClient.onPageStarted(this, current, null)
            webViewClient.onPageFinished(this, current)
        }
        override fun clearCache(includeDiskFiles: Boolean) { cacheClears++ }
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Hard reload fixture"
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) =
            callback.onComplete(requestId)
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            val cached = if (cachedScripts) {
                """[{"url":"http://127.0.0.1:45179/controls.js","size":7455}]"""
            } else "[]"
            val probe = """{"nodes":2,"canvas":false,"hidden":false,"visibility_state":"visible",
                "frame_count":10,"last_frame_ms":1700000000000,"since_last_frame_ms":30,
                "hook_age_ms":3000,"frozen":false,"dpr":1.5,"css_width":800,"css_height":1280,
                "cached_scripts":$cached}"""
            val output = if (script.contains("cached_scripts")) probe else "null"
            callback?.onReceiveValue(if (output == "null") output else JSONObject.quote(output))
        }
    }

    private suspend fun open(tools: BrowserTools, url: String, hardReload: Boolean = false): JSONObject {
        val args = JSONObject().put("url", url).put("mode", "visual")
        if (hardReload) args.put("hard_reload", true)
        val result = tools.prepare(AgentToolCall("open", "browser_open", args.toString()))!!.execute()
        return JSONObject(result.content)
    }

    @Test fun reopeningSameUrlHardReloadsAndWarnsAboutCachedModules() = runBlocking {
        val session = BrowserSession(app, null).also { activeSession = it }
        session.beginAgentRun("reload")
        val tools = BrowserTools(session)
        val page = Page().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }
        val url = "https://example.test/app"
        val first = open(tools, url)
        assertFalse(first.toString(), first.has("error"))
        assertEquals(1, page.loads.size)
        page.cachedScripts = true
        val second = open(tools, url)
        assertFalse(second.toString(), second.has("error"))
        assertEquals(2, page.loads.size)
        assertEquals(1, page.cacheClears)
        assertEquals(WebSettings.LOAD_NO_CACHE, page.cacheModeDuringLoad)
        assertTrue(second.optBoolean("hard_reloaded"))
        assertTrue(second.getString("stale_module_warning").contains("controls.js"))
        assertEquals("http://127.0.0.1:45179/controls.js",
            second.getJSONArray("stale_modules").getString(0))
        assertEquals(800, second.getJSONObject("viewport").getInt("css_width"))
        assertEquals(1.5, second.getJSONObject("viewport").getDouble("device_pixel_ratio"), 0.0001)
    }

    @Test fun explicitHardReloadClearsCacheAndChromeReloadBypassesIt() = runBlocking {
        val session = BrowserSession(app, null).also { activeSession = it }
        session.beginAgentRun("reload")
        val tools = BrowserTools(session)
        val page = Page().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }
        val url = "https://example.test/fresh"
        val opened = open(tools, url, hardReload = true)
        assertFalse(opened.toString(), opened.has("error"))
        assertEquals(1, page.cacheClears)
        assertEquals(WebSettings.LOAD_NO_CACHE, page.cacheModeDuringLoad)
        page.cachedScripts = true
        session.reload()
        assertEquals(1, page.reloads)
        assertEquals(2, page.cacheClears)
        assertEquals(WebSettings.LOAD_NO_CACHE, page.cacheModeDuringReload)
        assertTrue(session.state.value.notice.orEmpty().contains("controls.js"))
    }
}

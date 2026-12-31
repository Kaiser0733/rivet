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
class BrowserFrozenStatusJiTTest {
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
        var probeJson = ""
        override fun loadUrl(url: String) {
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Frozen fixture"
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) =
            callback.onComplete(requestId)
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            val output = if (script.contains("cached_scripts")) probeJson else "null"
            callback?.onReceiveValue(if (output == "null") output else JSONObject.quote(output))
        }
    }

    private fun probeJson(hidden: Boolean, frozen: Boolean, shader: String): String =
        """{"nodes":4,"canvas":false,"hidden":$hidden,
           "visibility_state":"${if (hidden) "hidden" else "visible"}",
           "frame_count":${if (hidden) 1 else 10},"last_frame_ms":${if (hidden) 123456 else 1700000000000},
           "since_last_frame_ms":${if (hidden) 5000 else 40},"hook_age_ms":5000,"frozen":$frozen,
           "dpr":1.5,"css_width":800,"css_height":1280,"cached_scripts":[],"shader":$shader}"""

    private val noShader = """{"first_error":null,"errors":[],"compile_errors":0,"link_errors":0,
        "webgl_error_count":0,"context_lost":false}"""
    private val shaderError = """{"first_error":"ERROR: redefinition of 'vViewPosition'",
        "errors":["ERROR: redefinition of 'vViewPosition'"],"compile_errors":1,"link_errors":0,
        "webgl_error_count":2,"context_lost":false}"""

    @Test fun statusSurfacesHiddenFrozenPageFramesDprAndPinnedShaderError() = runBlocking {
        val session = BrowserSession(app, null).also { activeSession = it }
        session.beginAgentRun("frozen")
        val tools = BrowserTools(session)
        val page = Page().apply {
            probeJson = probeJson(hidden = false, frozen = false, shader = noShader)
            layout(0, 0, 1200, 1920)
            right = 1200
            bottom = 1920
            session.attach(this)
        }
        val url = "http://127.0.0.1:45179/index.html"
        val opened = tools.prepare(AgentToolCall("open", "browser_open",
            JSONObject().put("url", url).put("mode", "visual").toString()))!!.execute()
        assertFalse(opened.content, opened.error)
        val openJson = JSONObject(opened.content)
        assertEquals(800, openJson.getJSONObject("viewport").getInt("css_width"))
        assertEquals(1280, openJson.getJSONObject("viewport").getInt("css_height"))
        assertEquals(1.5, openJson.getJSONObject("viewport").getDouble("device_pixel_ratio"), 0.0001)

        val healthy = JSONObject(tools.prepare(AgentToolCall("s1", "browser_status", "{}"))!!.execute().content)
        assertTrue(healthy.toString(), healthy.getBoolean("healthy"))
        assertFalse(healthy.getBoolean("frozen"))
        assertEquals(10, healthy.getInt("frame_count"))
        assertEquals(800, healthy.getJSONObject("viewport").getInt("css_width"))
        assertEquals(1.5, healthy.getJSONObject("viewport").getDouble("device_pixel_ratio"), 0.0001)

        page.probeJson = probeJson(hidden = true, frozen = true, shader = shaderError)
        val frozen = JSONObject(tools.prepare(AgentToolCall("s2", "browser_status", "{}"))!!.execute().content)
        assertTrue(frozen.toString(), frozen.getBoolean("alive"))
        assertTrue(frozen.getBoolean("page_ready"))
        assertFalse("a frozen page is not healthy", frozen.getBoolean("healthy"))
        assertTrue(frozen.getBoolean("frozen"))
        assertTrue(frozen.getBoolean("document_hidden"))
        assertEquals("hidden", frozen.getString("visibility_state"))
        assertEquals(1, frozen.getInt("frame_count"))
        assertEquals(123456L, frozen.getLong("last_frame_ms"))
        assertEquals(5000L, frozen.getLong("since_last_frame_ms"))
        assertTrue(frozen.getString("hint").contains("frozen", ignoreCase = true))
        assertTrue(frozen.getString("hint").contains("hidden", ignoreCase = true))
        val shader = frozen.getJSONObject("shader_diagnostics")
        assertTrue(shader.getString("first_error").contains("vViewPosition"))
        assertEquals(1, shader.getInt("compile_errors"))
        assertEquals(2, shader.getInt("webgl_error_count"))
        assertEquals(shader.getString("first_error"), frozen.getString("first_shader_error"))
    }
}

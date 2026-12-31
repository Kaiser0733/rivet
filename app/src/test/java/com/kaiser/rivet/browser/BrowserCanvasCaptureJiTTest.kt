package com.kaiser.rivet.browser

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import java.io.ByteArrayOutputStream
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
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserCanvasCaptureJiTTest {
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

    private fun pngDataUrl(color: Int, width: Int = 4, height: Int = 4): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val bytes = ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        bitmap.recycle()
        return "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @Test fun canvasComposerDrawsPixelsAtDeviceDprRect() {
        val target = Bitmap.createBitmap(1200, 1920, Bitmap.Config.ARGB_8888)
        target.eraseColor(Color.WHITE)
        try {
            val capture = BrowserCanvasCapture(
                layers = listOf(BrowserCanvasLayer(
                    x = 100.0, y = 200.0, width = 100.0, height = 100.0,
                    pixelWidth = 4, pixelHeight = 4,
                    dataUrl = pngDataUrl(Color.RED),
                )),
                devicePixelRatio = 1.5,
                cssWidth = 800,
                cssHeight = 1280,
            )
            val result = BrowserCanvasComposer.composite(target, capture)
            assertEquals(1, result.captured)
            assertEquals(0, result.skipped)
            assertEquals(null, result.warning)
            assertEquals(Color.RED, target.getPixel(160, 310))
            assertEquals(Color.RED, target.getPixel(290, 440))
            assertEquals(Color.WHITE, target.getPixel(20, 20))
        } finally {
            target.recycle()
        }
    }

    @Test fun canvasComposerReportsFailedLayersAndBlankCanvases() {
        val target = Bitmap.createBitmap(800, 1280, Bitmap.Config.ARGB_8888)
        target.eraseColor(Color.WHITE)
        try {
            val failed = BrowserCanvasCapture(
                layers = listOf(BrowserCanvasLayer(
                    x = 0.0, y = 0.0, width = 50.0, height = 50.0,
                    error = "Tainted canvas",
                )),
                cssWidth = 800,
                cssHeight = 1280,
            )
            val failedResult = BrowserCanvasComposer.composite(target, failed)
            assertEquals(0, failedResult.captured)
            assertTrue(failedResult.warning!!.contains("Tainted canvas"))
            val transparent = pngDataUrl(Color.TRANSPARENT)
            val blank = BrowserCanvasCapture(
                layers = listOf(BrowserCanvasLayer(
                    x = 0.0, y = 0.0, width = 50.0, height = 50.0,
                    dataUrl = transparent,
                )),
                cssWidth = 800,
                cssHeight = 1280,
            )
            val blankResult = BrowserCanvasComposer.composite(target, blank)
            assertEquals(0, blankResult.captured)
            assertEquals(1, blankResult.skipped)
            assertTrue(blankResult.warning!!.contains("blank"))
        } finally {
            target.recycle()
        }
    }

    private inner class Page(val probeJson: String, val canvasJson: String) : WebView(app) {
        var location: String? = null
        var loadCount = 0
        override fun loadUrl(url: String) {
            loadCount++
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Canvas fixture"
        override fun draw(canvas: Canvas) { canvas.drawColor(Color.WHITE) }
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) =
            callback.onComplete(requestId)
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            val output = when {
                script.contains("__rivetStep = {requested") -> "true"
                script.contains("window.__rivetStep ||") -> """{"requested":2,"completed":2,"done":true}"""
                script.contains("__rivetCanvasCapture") -> canvasJson
                script.contains("cached_scripts") -> probeJson
                script.contains("__rivetPageHooks") -> "true"
                else -> "null"
            }
            val encoded = if (output == "null" || output == "true") output else JSONObject.quote(output)
            callback?.onReceiveValue(encoded)
        }
    }

    @Test fun browserShotStepsFramesCompositesCanvasAndSavesPngToProject() = runBlocking {
        val session = BrowserSession(app, null).also { activeSession = it }
        session.beginAgentRun("canvas")
        val tools = BrowserTools(session)
        var savedPath: String? = null
        var savedBytes: ByteArray? = null
        session.shotSaver = { path, bytes ->
            savedPath = path
            savedBytes = bytes
            path
        }
        val probe = """{"nodes":8,"canvas":true,"canvas_count":1,"hidden":false,
            "visibility_state":"visible","frame_count":20,"last_frame_ms":1700000000000,
            "since_last_frame_ms":50,"hook_age_ms":4000,"frozen":false,"dpr":1.5,
            "css_width":800,"css_height":1280,"cached_scripts":[],
            "shader":{"first_error":null,"errors":[],"compile_errors":0,"link_errors":0,
              "webgl_error_count":0,"context_lost":false}}"""
        val canvas = JSONObject()
            .put("dpr", 1.5)
            .put("css_width", 800)
            .put("css_height", 1280)
            .put("canvases", org.json.JSONArray().put(JSONObject()
                .put("x", 100.0).put("y", 200.0).put("w", 100.0).put("h", 100.0)
                .put("sw", 4).put("sh", 4).put("data", pngDataUrl(Color.RED))))
            .toString()
        val view = Page(probe, canvas).apply {
            layout(0, 0, 1200, 1920)
            right = 1200
            bottom = 1920
            session.attach(this)
        }
        val url = "http://127.0.0.1:45179/index.html"
        session.openVisual(url, userInitiated = false, agentAction = true)
        val call = AgentToolCall("shot", "browser_shot",
            """{"frames":2,"save_path":"_tmp/capture.png"}""")
        val result = tools.prepare(call)!!.execute()
        assertFalse(result.content, result.error)
        val json = JSONObject(result.content)
        assertEquals("image/png", json.getString("mime"))
        assertEquals("_tmp/capture.png", json.getString("project_path"))
        assertEquals("_tmp/capture.png", savedPath)
        assertEquals("image/png", json.getString("project_mime"))
        assertEquals(1.5, json.getDouble("device_pixel_ratio"), 0.0001)
        assertEquals(800, json.getJSONObject("viewport").getInt("css_width"))
        assertEquals(1.5, json.getJSONObject("viewport").getDouble("device_pixel_ratio"), 0.0001)
        assertEquals(1, json.getInt("canvas_count"))
        assertEquals(1, json.getInt("canvases_captured"))
        assertEquals(2, json.getInt("frames_requested"))
        assertEquals(2, json.getInt("frames_rendered"))
        assertFalse(json.getBoolean("frozen"))
        val bytes = requireNotNull(savedBytes)
        assertTrue(bytes.size > 8)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        assertEquals(1200, bitmap.width)
        assertEquals(1920, bitmap.height)
        assertEquals(Color.RED, bitmap.getPixel(160, 310))
        bitmap.recycle()
        assertEquals(1, view.loadCount)
    }
}

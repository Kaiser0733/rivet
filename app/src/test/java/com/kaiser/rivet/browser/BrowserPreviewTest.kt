package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
class BrowserPreviewTest {
    private lateinit var session: BrowserSession
    private lateinit var tabs: BrowserSnapshotStore
    private val server = MockWebServer()
    private val rendered = mutableListOf<String>()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val response = MockResponse().setHeader("Content-Type", "application/json")
                return if (request.method == "HEAD") response else response.setBody("""{"finished":true}""")
            }
        }
        server.start()
        val app: Application = RuntimeEnvironment.getApplication()
        session = BrowserSession(app, null)
        tabs = BrowserSnapshotStore(File(app.filesDir, "browser-snapshots"))
        val view = object : WebView(app) {
            private var location: String? = null
            override fun getUrl(): String? = location
            override fun loadUrl(url: String) {
                rendered += url
                location = url
                webViewClient.onPageStarted(this, url, null)
                webViewClient.onPageFinished(this, url)
            }
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                callback?.onReceiveValue("null")
            }
        }
        view.layout(0, 0, 720, 1480)
        session.attach(view)
        view.right = 720
        view.bottom = 1480
    }

    @After fun tearDown() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
        server.shutdown()
    }

    private suspend fun open(path: String, args: JSONObject = JSONObject()) = BrowserTools(session)
        .prepare(AgentToolCall("open", "browser_open", args.put("url", server.url(path).toString()).toString()))!!
        .execute()

    @Test fun aProjectPreviewHasOneVisualLoadAndNoPreflightFetch() = runBlocking {
        val url = server.url("/preview").toString()
        session.previewStarter = { root, entry ->
            assertEquals("web", root)
            assertEquals("index.html", entry)
            url
        }
        val result = open("/ignored", JSONObject().put("preview_root", "web").put("preview_entry", "index.html"))
        assertFalse(result.content, result.error)
        assertEquals(listOf(url), rendered)
        assertEquals("a rendered preview has no reader GET or HTTP HEAD", 0, server.requestCount)
        assertEquals("visual", JSONObject(result.content).getString("mode"))
    }

    @Test fun rawTextArrivesInOpenEvenWhenVisualWasRequested() = runBlocking {
        val result = open("/job.json", JSONObject().put("mode", "visual"))
        assertFalse(result.content, result.error)
        val reply = JSONObject(result.content)
        assertEquals("raw text must bypass the WebView", emptyList<String>(), rendered)
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals("""{"finished":true}""", reply.getString("text"))
        assertEquals("reader", reply.getString("mode"))
        assertTrue(reply.getBoolean("is_last"))
        assertFalse(reply.getBoolean("needs_renderer"))
    }

    @Test fun callerCanRequestAReaderForANonRawLocalPage() = runBlocking {
        val result = open("/job", JSONObject().put("mode", "reader"))
        assertFalse(result.content, result.error)
        assertTrue("reader mode should not load a WebView", rendered.isEmpty())
        assertEquals("""{"finished":true}""", JSONObject(result.content).getString("text"))
        assertEquals(1, server.requestCount)
    }

    @Test fun opensReuseTheFirstTabUntilAnotherIsExplicitlyRequested() = runBlocking {
        for (i in 1..4) {
            val args = if (i % 2 == 0) JSONObject().put("new_tab", false) else JSONObject()
            val result = open("/job$i", args)
            assertFalse(result.content, result.error)
        }
        assertEquals(1, tabs.loadAll().size)
        val first = tabs.activeWindow()
        assertFalse(open("/second", JSONObject().put("new_tab", true)).error)
        val second = tabs.activeWindow()
        assertTrue(second != null && second != first)
        assertFalse(open("/continued").error)
        assertEquals(second, tabs.activeWindow())
        assertEquals(2, tabs.loadAll().size)
        assertFalse(open("/third", JSONObject().put("new_tab", true)).error)
        assertTrue(tabs.activeWindow() != second)
        assertEquals(3, tabs.loadAll().size)
    }

    @Test fun conflictingTabFlagsDoNotNavigate() = runBlocking {
        repeat(2) {
            val result = open("/ambiguous", JSONObject().put("new_tab", false).put("new_window", true))
            assertEquals("invalid_arguments", JSONObject(result.content).optString("error"))
        }
        assertTrue(tabs.loadAll().isEmpty())
        assertTrue(rendered.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun aStringFlagDoesNotOpenATab() = runBlocking {
        val result = open("/wrong-flag", JSONObject().put("new_tab", "true"))
        assertTrue(result.content, result.error)
        assertEquals("invalid_arguments", JSONObject(result.content).getString("error"))
        assertTrue(tabs.loadAll().isEmpty())
        assertTrue(rendered.isEmpty())
        assertEquals(0, server.requestCount)
    }
}

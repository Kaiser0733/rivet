package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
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
class BrowserEngineRegressionTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        tools = BrowserTools(session)
        session.beginAgentRun("test")
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private inner class PageView : WebView(app) {
        var loads = 0
        var stops = 0
        var location: String? = null
        var hangJs = false
        var onLoad: (String) -> Unit = { url -> webViewClient.onPageFinished(this, url) }
        override fun loadUrl(url: String) {
            loads++
            location = url
            onLoad(url)
        }
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Test page"
        override fun stopLoading() { stops++ }
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) = callback.onComplete(requestId)
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (!hangJs) callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    private fun attach(): PageView = PageView().apply {
        layout(0, 0, 800, 1200)
        session.attach(this)
        right = 800
        bottom = 1200
    }

    private suspend fun open(url: String, mode: String = "visual"): JSONObject {
        val args = JSONObject().put("url", url).put("mode", mode)
        val call = AgentToolCall("open", "browser_open", args.toString())
        return JSONObject(tools.prepare(call)!!.execute().content)
    }

    @Test fun publicOpenRunsOnlyTheChosenLoader() = runBlocking {
        val gets = java.util.concurrent.atomic.AtomicInteger()
        val reader = fixtureReader("<article>${"public article ".repeat(24)}</article>") { gets.incrementAndGet() }
        BrowserSession::class.java.getDeclaredField("readerService").apply {
            isAccessible = true
            set(session, reader)
        }
        val view = attach()
        val url = "https://example.test/article"
        val asText = open(url, mode = "auto")
        assertFalse(asText.toString(), asText.has("error"))
        assertEquals("One reader GET with no visual navigation", 1, gets.get() + view.loads)
        assertEquals(1, gets.get())
        session.onRendererReleased(view) { null }

        val fresh = attach()
        val visual = open(url, mode = "visual")
        assertFalse(visual.toString(), visual.has("error"))
        assertEquals("No reader probe before an explicit visual load", 1, gets.get())
        assertEquals(1, fresh.loads)
    }

    @Test fun aVisualPreviewLoadsOnceWithoutAnExtraHttpProbe() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("preview"))
            val view = attach()
            val result = open(server.url("/page").toString())
            assertFalse(result.toString(), result.has("error"))
            assertEquals(1, view.loads)
            assertEquals("An extra request happened before WebView navigation", 0, server.requestCount)
        }
    }

    @Test fun rawOpenAndReadUseOneGetNotTheAlreadyAttachedRenderer() = runBlocking {
        MockWebServer().use { server ->
            val text = "  val answer = 42\n"
            server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(text))
            val view = attach()
            val url = server.url("/source.txt").toString()
            val result = open(url, "auto")
            assertEquals(text, result.optString("text"))
            val status = session.status()
            assertEquals(url, status.url)
            assertTrue(status.pageReady)
            assertEquals(text, session.read().text)
            assertEquals(text, session.read(visibleOnly = false).text)
            assertEquals(0, view.loads)
            assertEquals(1, server.requestCount)
        }
    }

    private suspend fun tool(name: String, args: JSONObject = JSONObject()): JSONObject =
        JSONObject(tools.prepare(AgentToolCall(name, name, args.toString()))!!.execute().content)

    @Test fun aRefusedActionStopsTheReaderCardUntilTheNextSuccessfulAction() = runBlocking {
        var gets = 0
        val body = "<article>" + "ready ".repeat(64) + "</article>"
        val reader = fixtureReader(body) { gets++ }
        BrowserSession::class.java.getDeclaredField("readerService").apply { isAccessible = true; set(session, reader) }
        val url = "https://example.test/job"
        val text = open(url, "auto").getString("text")
        val memory = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(memory).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 490L shl 20 })
        repeat(2) {
            val refused = tool("browser_click", JSONObject().put("selector", "#run"))
            assertEquals("browser_renderer_blocked", refused.getString("error"))
            assertEquals(url, session.state.value.chatPage?.url)
            assertFalse(session.state.value.chatBrowserWorking)
            assertTrue("The card must explain the memory refusal, not say Done",
                session.state.value.chatBrowserError.orEmpty().contains("memory"))
            tool("browser_status")
            assertNotNull(session.state.value.chatBrowserError)
        }
        val badChunk = tool("browser_read", JSONObject().put("chunk", 2))
        assertEquals("browser_chunk_out_of_range", badChunk.getString("error"))
        assertEquals(badChunk.getString("detail"), session.state.value.chatBrowserError)
        assertEquals(text, tool("browser_read").getString("text"))
        assertNull(session.state.value.chatBrowserError)
        assertEquals(1, gets)
    }

    @Test fun rawWhitespaceAndZeroBytesAreBothReadableChunks() = runBlocking {
        MockWebServer().use { server ->
            for (body in listOf(" \t\n", "")) {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(body))
                val result = open(server.url("/blank.txt").toString(), "auto")
                assertEquals("Missing source chunk in $result", 1, result.getInt("chunks"))
                assertEquals(body, result.getString("text"))
                assertTrue(result.getBoolean("is_last"))
                repeat(2) { assertEquals(body, tool("browser_read").getString("text")) }
                assertEquals("browser_chunk_out_of_range",
                    tool("browser_read", JSONObject().put("chunk", 1)).getString("error"))
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun anExplicitTextReaderReturnsSourceRatherThanArticleText() = runBlocking {
        MockWebServer().use { server ->
            val source = "<state status=\"running\"><name>Job</name></state>\n"
            for (type in listOf("text/xml", "text/vnd.fixture+xml", "text/html")) {
                server.enqueue(MockResponse().setHeader("Content-Type", "$type; charset=UTF-8").setBody(source))
                val result = open(server.url("/job").toString(), "reader")
                assertEquals("$type: $result", source, result.optString("text"))
                assertFalse(result.getBoolean("needs_renderer"))
                repeat(2) { assertEquals(source, tool("browser_read").getString("text")) }
            }
            server.enqueue(MockResponse().setResponseCode(404).setBody(source))
            val failure = open(server.url("/missing.xml").toString(), "reader")
            assertEquals("browser_http", failure.getString("error"))
            assertFalse(failure.has("text"))
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun loadTimeoutStopsNavigationAndNamesTheDeadline() = runTest {
        val view = attach().apply { onLoad = {} }
        val failure = runCatching { session.openVisual("https://example.test/stuck", false) }.exceptionOrNull()
        assertEquals("browser_timeout", (failure as? BrowserFailure)?.code)
        assertTrue(failure!!.message.orEmpty().contains("30s"))
        assertTrue("load still running", view.stops > 0)
    }

    @Test fun outerCancellationDoesNotBecomeAPageTimeout() = runTest {
        val view = attach().apply { onLoad = {} }
        val result = withTimeoutOrNull(50) { session.openVisual("https://example.test/stuck", false) }
        assertNull(result)
        assertTrue("cancelled load still running", view.stops > 0)
    }

    @Test fun internalDomReadCannotWaitForeverForAJsCallback() = runTest {
        val view = attach()
        view.loadUrl("https://example.test/read")
        view.hangJs = true
        val error = withTimeoutOrNull(7_000) {
            runCatching { session.read() }.exceptionOrNull() as? BrowserFailure
        }
        assertEquals("browser_eval_timeout", error?.code)
    }

    @Test fun aRendererDeathWakesTheLoadAndPreservesTheStoppedCard() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse())
            val url = server.url("/running").toString()
            val view = attach().apply { onLoad = { webViewClient.onRenderProcessGone(this, null) } }
            val result = open(url)
            assertEquals("browser_renderer_died", result.optString("error"))
            assertFalse(session.state.value.chatBrowserWorking)
            assertNotNull(session.state.value.chatPage)
            assertTrue(session.state.value.error.orEmpty().contains("renderer", ignoreCase = true))
            session.onRendererReleased(view) { null }
            val status = session.status()
            assertFalse(status.healthy)
            assertTrue(status.lastError.orEmpty().contains("renderer", ignoreCase = true))
            server.enqueue(MockResponse())
            val next = async(start = CoroutineStart.UNDISPATCHED) { open(url) }
            val fresh = attach()
            assertFalse(next.await().has("error"))
            assertEquals(1, fresh.loads)
            assertEquals(1, view.loads)
        }
    }

    private fun installHeadlessFactory() {
        val field = runCatching {
            BrowserSession::class.java.getDeclaredField("headlessRendererFactory")
        }.getOrNull() ?: return
        field.isAccessible = true
        field.set(session, { _: android.content.Context ->
            PageView().apply {
                right = 800
                bottom = 1200
            }
        })
    }

    @Test fun missingHostStartsAHeadlessRendererAndLoadsThePage() = runTest {
        installHeadlessFactory()
        val url = "https://example.test/view"
        val opening = async(start = CoroutineStart.UNDISPATCHED) { open(url) }
        advanceTimeBy(600)
        runCurrent()
        if (!opening.isCompleted) advanceTimeBy(9_000)
        runCurrent()
        val result = opening.await()
        assertFalse(result.toString(), result.has("error"))
        assertTrue(session.state.value.rendererVisible)
        assertTrue(session.state.value.pageReady)
    }

    @Test fun paintWatchdogSamplesASmallFrameButUserScreenshotKeepsTheViewport() = runTest {
        val view = attach()
        view.loadUrl("https://example.test/paint")
        val probe = session.paintCapture(view)!!
        assertTrue("paint probe was ${probe.width}x${probe.height}", maxOf(probe.width, probe.height) <= 480)
        val shot = session.screenshot()
        assertEquals(800, shot.width)
        assertEquals(1200, shot.height)
    }
}

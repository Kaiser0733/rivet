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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
@Config(manifest = Config.NONE, sdk = [28], qualifiers = "w360dp-h720dp")
class BrowserFeedbackJiTTest {
    private lateinit var app: Application
    private var activeSession: BrowserSession? = null

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        val manager = requireNotNull(app.getSystemService(ActivityManager::class.java))
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply {
                availMem = 3L shl 30
                totalMem = 4L shl 30
            })
    }

    @After fun tearDown() {
        activeSession?.let { session ->
            session.endSession()
            runBlocking { session.awaitPendingWorkForTest() }
        }
        Dispatchers.resetMain()
    }

    private fun response(request: Request, code: Int, type: String, body: ByteArray,
                         extra: Map<String, String> = emptyMap()) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .header("Content-Type", type)
        .apply { extra.forEach { (key, value) -> header(key, value) } }
        .body(body.toResponseBody(type.toMediaType())).build()

    private fun textResponse(request: Request, code: Int, type: String, body: String, extra: Map<String, String> = emptyMap()) =
        response(request, code, type, body.toByteArray(Charsets.UTF_8), extra)

    private fun sessionWith(handler: (Request) -> Response): BrowserSession {
        val client = OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build()
        val session = BrowserSession(app, null).also { activeSession = it }
        val field = BrowserSession::class.java.getDeclaredField("readerService")
        field.isAccessible = true
        field.set(session, ReaderService(client))
        return session
    }

    @Test fun googleSorryInterstitialAutomaticallyFallsBackToDuckDuckGo() = runBlocking {
        val article = "<html><head><title>Rivet results</title></head><body><main><h1>Rivet results</h1>" +
            "<p>" + "DuckDuckGo result for rivet. ".repeat(20) + "</p></main></body></html>"
        val session = sessionWith { request ->
            val url = request.url.toString()
            when {
                url.startsWith("https://www.google.com/sorry") -> textResponse(request, 200, "text/html; charset=utf-8",
                    "<html><body><h1>Our systems have detected unusual traffic from your computer network.</h1></body></html>")
                url == "https://html.duckduckgo.com/html/?q=rivet" -> textResponse(request, 200, "text/html; charset=utf-8", article)
                else -> textResponse(request, 404, "text/plain", "unexpected $url")
            }
        }
        val original = "https://www.google.com/sorry/index?continue=https%3A%2F%2Fwww.google.com%2Fsearch%3Fq%3Drivet&q=rivet"
        val result = session.openText(original)
        assertEquals("https://html.duckduckgo.com/html/?q=rivet", result.url)
        assertEquals(original, result.searchFallbackFrom)
        assertTrue(result.note.orEmpty().contains("DuckDuckGo"))
        assertTrue(result.text.orEmpty().contains("DuckDuckGo result"))
    }

    @Test fun googleSearchCaptchaWithoutQueryFailsAsBrowserCaptcha() = runBlocking {
        val session = sessionWith { request ->
            textResponse(request, 200, "text/html; charset=utf-8",
                "<html><body><h1>Our systems have detected unusual traffic from your computer network.</h1></body></html>")
        }
        val failure = runCatching { session.openText("https://www.google.com/search") }.exceptionOrNull()
        assertTrue("expected captcha failure, got $failure", failure is BrowserFailure)
        assertEquals("browser_captcha", (failure as BrowserFailure).code)
    }

    @Test fun pdfOpenAndReadReturnAStructuredNoteNotRawBytes() = runBlocking {
        val pdf = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n".toByteArray()
        val session = sessionWith { request -> response(request, 200, "application/pdf", pdf) }
        val result = session.openText("https://example.test/paper.pdf")
        assertTrue(result.pdf)
        assertEquals("application/pdf", result.contentType)
        assertEquals(pdf.size.toLong(), result.pdfBytes)
        assertTrue(result.note.orEmpty().startsWith("PDF document: paper.pdf"))
        assertTrue(result.note.orEmpty().contains("pypdf"))
        assertFalse(result.text.orEmpty().contains("%PDF-"))
        val read = session.read()
        assertTrue(read.text.contains("PDF document"))
        assertFalse(read.text.contains("%PDF-"))
    }

    @Test fun browserReadReportsCaptchaInsteadOfPageChanged() = runBlocking {
        val captcha = "<html><body><h1>Our systems have detected unusual traffic from your computer network.</h1>" +
            "<p>Please show you are not a robot.</p></body></html>"
        val session = BrowserSession(app, null).also { activeSession = it }
        session.beginAgentRun("chat", "run")
        val page = object : WebView(app) {
            private var location: String? = null
            override fun getUrl(): String? = location
            override fun getTitle(): String = "Google"
            override fun loadUrl(url: String) {
                location = url
                webViewClient.onPageStarted(this, url, null)
                webViewClient.onPageFinished(this, url)
            }
            override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) =
                callback.onComplete(requestId)
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                val value = when {
                    "documentElement.outerHTML" in script || "data-rivet-hidden" in script -> captcha
                    "innerText" in script || "textContent" in script ->
                        "Our systems have detected unusual traffic from your computer network."
                    else -> "null"
                }
                callback?.onReceiveValue(if (value == "null") value else JSONObject.quote(value))
            }
        }
        page.layout(0, 0, 720, 1480)
        page.right = 720
        page.bottom = 1480
        session.attach(page)
        val url = "https://www.google.com/search?q=rivet"
        val opened = session.openVisual(url, userInitiated = false, agentAction = true)
        assertEquals(url, opened.url)
        val failure = runCatching { session.read() }.exceptionOrNull()
        assertTrue("expected captcha failure, got $failure", failure is BrowserFailure)
        assertEquals("browser_captcha", (failure as BrowserFailure).code)
    }

    @Test fun readerPageStatusShowsReaderCapabilityAndRealViewport() = runBlocking {
        val article = "<html><head><title>Article</title></head><body><main><h1>Article</h1>" +
            "<p>" + "Readable sentence about events and details. ".repeat(30) + "</p></main></body></html>"
        val session = sessionWith { request -> textResponse(request, 200, "text/html; charset=utf-8", article) }
        session.beginAgentRun("chat", "run")
        session.openText("https://example.test/article")
        val status = session.status()
        assertTrue(status.alive)
        assertTrue(status.healthy)
        assertFalse(status.rendererAlive)
        assertTrue(status.readerReady)
        assertTrue(status.readerCapable)
        assertEquals("reader", status.mode)
        assertTrue("viewport width ${status.viewportWidth}", status.viewportWidth > 1)
        assertTrue("viewport height ${status.viewportHeight}", status.viewportHeight > 1)
        assertEquals("display", status.viewportSource)
        assertTrue(status.hint.orEmpty().contains("Reader text"))

        val tools = BrowserTools(session)
        val json = JSONObject(tools.prepare(AgentToolCall("s", "browser_status", "{}"))!!.execute().content)
        assertTrue(json.getBoolean("alive"))
        assertTrue(json.getBoolean("healthy"))
        assertFalse(json.getBoolean("renderer_alive"))
        assertTrue(json.getBoolean("reader_ready"))
        assertTrue(json.getBoolean("reader_capable"))
        assertEquals("display", json.getJSONObject("viewport").getString("source"))
        assertTrue(json.getJSONObject("viewport").getInt("width") > 1)
    }
}

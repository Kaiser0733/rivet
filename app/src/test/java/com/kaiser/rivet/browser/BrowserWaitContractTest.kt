package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserWaitContractTest {
    private val start = "http://127.0.0.1:3100/job"
    private var liveUrl = start
    private lateinit var session: BrowserSession
    private var probes = 0
    private var domProbe: ((String) -> String)? = null
    private var answer: (ValueCallback<String>?) -> Unit = { it?.onReceiveValue("null") }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app: Application = RuntimeEnvironment.getApplication()
        session = BrowserSession(app, null)
        val view = object : WebView(app) {
            override fun getUrl() = liveUrl
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                if (script.contains("var sel=")) {
                    probes++
                    val replay = domProbe
                    if (replay != null) callback?.onReceiveValue(JSONObject.quote(replay(script))) else answer(callback)
                } else callback?.onReceiveValue("null")
            }
        }
        view.layout(0, 0, 720, 1480)
        session.attach(view)
        view.right = 720
        view.bottom = 1480
        view.webViewClient.onPageFinished(view, start)
    }

    @After fun tearDown() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private suspend fun wait(args: String): AgentToolResult =
        BrowserTools(session).prepare(AgentToolCall("wait", "browser_wait_for", args))!!.execute()

    @Test fun exactUrlCanChangeDuringOneWaitWithoutDomOrScriptEvaluation() = runTest {
        val target = "$start#finished"
        launch { delay(750); liveUrl = target }
        val result = wait("""{"url":"$target","timeout_ms":30000,"poll_ms":250}""")
        assertFalse(result.content, result.error)
        val reply = JSONObject(result.content)
        assertTrue(reply.getBoolean("matched"))
        assertFalse(reply.getBoolean("timed_out"))
        assertEquals(target, reply.getString("url"))
        assertEquals(0, probes)
    }

    @Test fun aUrlConditionStillWorksWhenPageJavaScriptIsOff() = runTest {
        session.setAllowJs(false)
        val url = wait("""{"url":"$start","timeout_ms":500}""")
        assertFalse(url.content, url.error)
        val dom = wait("""{"selector":".ready","timeout_ms":500}""")
        assertEquals("browser_js_disabled", JSONObject(dom.content).getString("error"))
        assertEquals(0, probes)
    }

    @Test fun anAlreadyNavigatedTabIsObservedWithoutReloadingItsOldUrl() = runTest {
        val target = "$start#already-finished"
        liveUrl = target
        session.loadInteraction = { error("Wait should not navigate away from $target") }
        val result = wait("""{"url":"$target","timeout_ms":500}""")
        assertFalse(result.content, result.error)
        assertEquals(target, JSONObject(result.content).getString("url"))
    }

    @Test fun allConditionsMustMatchOnTheSamePage() = runTest {
        val target = "$start#done"
        answer = { callback ->
            callback?.onReceiveValue(JSONObject.quote("""{"selector":true,"text":${probes >= 2}}"""))
        }
        launch { delay(250); liveUrl = target }
        val reply = wait("""{"selector":".ready","text":"finished","url":"$target","timeout_ms":2000,"poll_ms":250}""")
        assertFalse(reply.content, reply.error)
        assertEquals(target, JSONObject(reply.content).getString("url"))
        assertEquals(2, probes)
    }

    @Test fun aSelectorIsPresentUntilItsLastVisibleMatchDisappears() = runTest {
        val nodeAvailable = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue("Node is needed to run the generated WebView script", nodeAvailable)
        val fixture = requireNotNull(javaClass.getResource("/browser/wait-dom.cjs")).readText()
        val inputs = listOf(listOf(false, true), listOf(true), listOf(false), emptyList())
        val wrong = mutableListOf<String>()
        for (visible in inputs) {
            domProbe = { script ->
                val process = ProcessBuilder("node", "-e", fixture, visible.joinToString(","))
                    .redirectErrorStream(true).start()
                process.outputStream.bufferedWriter().use { it.write(script) }
                try {
                    assertTrue("DOM replay stalled", process.waitFor(5, TimeUnit.SECONDS))
                    val output = process.inputStream.bufferedReader().readText().trim()
                    assertEquals(output, 0, process.exitValue())
                    output
                } finally { process.destroyForcibly() }
            }
            for (gone in listOf(false, true)) {
                val args = JSONObject().put("selector", ".ready").put("url", start).put("gone", gone).put("timeout_ms", 100)
                val expected = visible.any { it } != gone
                for (withText in listOf(false, true)) {
                    if (withText) args.put("text", "Job finished")
                    val reply = JSONObject(wait(args.toString()).content)
                    if (reply.getBoolean("matched") != expected || reply.getBoolean("timed_out") == expected) {
                        wrong += "visible=$visible gone=$gone withText=$withText matched=" + reply.getBoolean("matched")
                    }
                }
            }
        }
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    @Test fun stalledWebViewCallbackExpiresInsideTheRequestedBound() = runTest {
        answer = { }
        val result = kotlinx.coroutines.withTimeoutOrNull(2_000) {
            wait("""{"selector":"#complete","timeout_ms":100}""")
        }
        val reply = JSONObject(requireNotNull(result) { "Wait outlived its 100ms bound" }.content)
        assertEquals("browser_wait_timeout", reply.getString("error"))
        assertFalse(reply.getBoolean("matched"))
        assertTrue(reply.getBoolean("timed_out"))
        assertTrue(reply.getString("required_action").isNotBlank())
    }

    @Test fun anUnreadableSelectorProbeIsNeverReportedAsPresent() = runTest {
        val result = wait("""{"selector":"[","timeout_ms":300}""")
        assertTrue(result.content, result.error)
        assertEquals("browser_wait_probe_failed", JSONObject(result.content).getString("error"))
    }
}

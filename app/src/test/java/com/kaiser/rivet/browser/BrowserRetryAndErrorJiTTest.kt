package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import java.util.UUID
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
import org.junit.Assert.assertNotNull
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
class BrowserRetryAndErrorJiTTest {
    private lateinit var app: Application

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
    }

    @After fun tearDown() {
        runCatching { Dispatchers.resetMain() }
    }

    private class DeadBridge(
        private val scriptCode: String = "renderer_unresponsive",
        private val scriptDetail: String = "The Rivet Browser script bridge is unresponsive after one automatic recovery.",
    ) : IRivetBrowser.Stub() {
        val channel = UUID.randomUUID()
        var scriptCalls = 0
        var events: IBrowserClientEvents? = null

        override fun connect(version: Int, features: Int, clientHi: Long, clientLo: Long, events: IBrowserClientEvents?) {
            this.events = events
            events?.connected(version, features, clientHi, clientLo,
                channel.mostSignificantBits, channel.leastSignificantBits)
        }

        override fun status(channelHi: Long, channelLo: Long, sequence: Long) {}

        override fun command(channelHi: Long, channelLo: Long, sequence: Long, op: String?, argsJson: String?) {
            when (op) {
                "status" -> events?.reply(channelHi, channelLo, sequence, true, "", JSONObject()
                    .put("alive", true)
                    .put("healthy", false)
                    .put("status_detail", scriptDetail)
                    .put("url", "https://example.test/")
                    .put("title", "Example")
                    .put("loading", false)
                    .put("private_page", false)
                    .put("tab_count", 1)
                    .put("viewport", JSONObject().put("width", 0).put("height", 0))
                    .toString())
                "script" -> {
                    scriptCalls++
                    events?.reply(channelHi, channelLo, sequence, false, scriptCode,
                        JSONObject().put("detail", scriptDetail).toString())
                }
                "open" -> events?.reply(channelHi, channelLo, sequence, true, "", JSONObject()
                    .put("alive", true)
                    .put("healthy", false)
                    .put("url", "https://example.test/")
                    .put("title", "Example")
                    .put("dom_error", scriptCode)
                    .put("dom_error_detail", scriptDetail)
                    .put("viewport", JSONObject().put("width", 0).put("height", 0))
                    .toString())
            }
        }
    }

    private class FakePlatform(private val binder: IBinder) : CompanionPlatform {
        override val bridge = ComponentName(
            "com.kaiser.rivet.browser",
            "com.kaiser.rivet.browser.companion.ipc.BrowserBridgeService",
        )
        override fun verify() = BrowserLink.READY
        override fun bind(connection: ServiceConnection, autoCreate: Boolean): Boolean {
            connection.onServiceConnected(bridge, binder)
            return true
        }
        override fun unbind(connection: ServiceConnection) {}
        override fun isPeer(uid: Int) = true
        override suspend fun probeRunning() = true
    }

    @Test fun rendererUnresponsiveAndPageSlowHaveDistinctPlainActions() {
        val dead = AgentToolError.action("renderer_unresponsive")
        assertNotNull(dead)
        assertTrue(dead!!, "do not retry" in dead.lowercase())
        assertTrue(dead, "restart" in dead.lowercase())

        val slow = AgentToolError.action("page_slow")
        assertNotNull(slow)
        assertFalse(slow!!, "restart" in slow.lowercase())
        assertTrue(slow, "busy" in slow.lowercase() || "slow" in slow.lowercase() || "too long" in slow.lowercase())
    }

    @Test fun runnerReportsUnresponsiveBridgeWithoutStatusRetryLoop() = runBlocking {
        val bridge = DeadBridge()
        val link = CompanionDrivingLink(app, FakePlatform(bridge), handshakeTimeoutMs = 500)
        val runner = CompanionBrowserRunner(app, link, "proj")

        val eval = runner.prepare(AgentToolCall("e1", "browser_eval", """{"expression":"document.title"}"""))!!.execute()
        assertTrue(eval.error)
        val evalJson = JSONObject(eval.content)
        assertEquals("renderer_unresponsive", evalJson.getString("error"))
        assertTrue(evalJson.getString("required_action"),
            "do not retry" in evalJson.getString("required_action").lowercase())
        assertFalse(evalJson.getString("required_action"),
            "check rivet browser state with browser_status" in evalJson.getString("required_action").lowercase())

        val read = runner.prepare(AgentToolCall("r1", "browser_read", "{}"))!!.execute()
        assertTrue(read.error)
        assertEquals("renderer_unresponsive", JSONObject(read.content).getString("error"))

        val console = runner.prepare(AgentToolCall("c1", "browser_console", "{}"))!!.execute()
        assertTrue(console.error)
        assertEquals("renderer_unresponsive", JSONObject(console.content).getString("error"))

        val wait = runner.prepare(AgentToolCall("w1", "browser_wait_for", """{"selector":"body"}"""))!!.execute()
        assertTrue(wait.error)
        assertEquals("renderer_unresponsive", JSONObject(wait.content).getString("error"))

        val open = runner.prepare(AgentToolCall("o1", "browser_open", """{"url":"https://example.test/"}"""))!!.execute()
        assertTrue(open.content, "renderer_unresponsive" in open.content)

        val status = runner.prepare(AgentToolCall("s1", "browser_status", "{}"))!!.execute()
        val statusJson = JSONObject(status.content)
        assertFalse(status.content, statusJson.optBoolean("healthy", true))
        assertTrue(status.content, statusJson.optString("hint").isNotBlank())
    }
}

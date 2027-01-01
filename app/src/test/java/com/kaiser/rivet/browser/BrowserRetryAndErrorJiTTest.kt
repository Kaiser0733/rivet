package com.kaiser.rivet.browser

import android.app.Application
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolError
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserRetryAndErrorJiTTest {
    private lateinit var app: Application

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
    }

    @After fun tearDown() = Unit

    @Test fun rendererUnresponsiveAndPageSlowHaveDistinctPlainActions() {
        val dead = AgentToolError.action("renderer_unresponsive")
        assertNotNull(dead)
        assertTrue(dead!!, "do not retry" in dead.lowercase())
        assertTrue(dead, "restart" in dead.lowercase())

        val slow = AgentToolError.action("page_slow")
        assertNotNull(slow)
        assertFalse(slow!!, "restart" in slow.lowercase())
        assertTrue(slow, "busy" in slow.lowercase() || "slow" in slow.lowercase() || "too long" in slow.lowercase())
        for (code in listOf("browser_firefox_not_paired", "browser_firefox_disconnected",
            "browser_firefox_relay_unavailable")) {
            assertTrue(code, "built-in browser" in AgentToolError.action(code).orEmpty().lowercase())
        }
    }

    @Test fun runnerReportsUnresponsiveFirefoxBridgeWithoutStatusRetryLoop() = runBlockingTest {
        val token = FirefoxRelayProtocol.randomToken()
        val key = FirefoxRelayProtocol.keyFromToken(token)
        val tokenId = "runner-token"
        val store = MemoryRelayStore(listOf(FirefoxPairing(
            tokenId, FirefoxRelayProtocol.encodeKey(key), "Firefox", 1L)))
        val server = FirefoxRelayServer(store, ports = listOf(0))
        server.start()
        val ready = CountDownLatch(1)
        val scriptDetail = "The Firefox script bridge is unresponsive after one automatic recovery."
        val extension = TestFirefoxExtension(server.port).connect { msg, ws ->
            when (msg.string("type")) {
                "hello" -> {
                    val nonce = msg.string("nonce")!!
                    ws.send(buildJsonObject {
                        put("type", "auth")
                        put("protocol", 1)
                        put("tokenId", tokenId)
                        put("clientNonce", "client-nonce")
                        put("proof", FirefoxRelayProtocol.authProof(key, "client-nonce", nonce))
                    }.toString())
                }
                "ready" -> ready.countDown()
                "request" -> {
                    val id = msg["id"].toString()
                    val result = when (msg.string("method")) {
                        "status" -> buildJsonObject {
                            put("type", "response"); put("id", id)
                            put("ok", true)
                            put("result", buildJsonObject {
                                put("alive", true); put("healthy", false)
                                put("status_detail", scriptDetail)
                                put("url", "https://example.test/"); put("title", "Example")
                                put("loading", false); put("tab_count", 1)
                                put("viewport", buildJsonObject { put("width", 0); put("height", 0) })
                            })
                        }
                        "script" -> buildJsonObject {
                            put("type", "response"); put("id", id)
                            put("ok", false); put("error", "renderer_unresponsive")
                            put("detail", scriptDetail)
                        }
                        else -> buildJsonObject {
                            put("type", "response"); put("id", id)
                            put("ok", false); put("error", "renderer_unresponsive")
                            put("detail", scriptDetail)
                        }
                    }
                    ws.send(result.toString())
                }
            }
        }
        try {
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            val link = FirefoxRelayLink(direct = server)
            val runner = FirefoxRelayRunner(app, link, "proj")

            val eval = runner.prepare(AgentToolCall("e1", "browser_eval", """{"expression":"document.title"}"""))!!.execute()
            assertTrue(eval.error)
            val evalJson = JSONObject(eval.content)
            assertEquals("renderer_unresponsive", evalJson.getString("error"))
            assertTrue(evalJson.getString("required_action"),
                "do not retry" in evalJson.getString("required_action").lowercase())

            val read = runner.prepare(AgentToolCall("r1", "browser_read", "{}"))!!.execute()
            assertTrue(read.error)
            assertEquals("renderer_unresponsive", JSONObject(read.content).getString("error"))

            val console = runner.prepare(AgentToolCall("c1", "browser_console", "{}"))!!.execute()
            assertTrue(console.error)
            assertEquals("renderer_unresponsive", JSONObject(console.content).getString("error"))

            val status = runner.prepare(AgentToolCall("s1", "browser_status", "{}"))!!.execute()
            val statusJson = JSONObject(status.content)
            assertFalse(status.content, statusJson.optBoolean("healthy", true))
            assertTrue(status.content, statusJson.optString("hint").isNotBlank())
            assertEquals("firefox", statusJson.optString("backend"))
        } finally {
            extension.close()
            server.close()
        }
    }

    private fun runBlockingTest(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }

    private fun kotlinx.serialization.json.JsonObject.string(key: String): String? =
        (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
}

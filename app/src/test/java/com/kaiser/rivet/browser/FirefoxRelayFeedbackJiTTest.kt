package com.kaiser.rivet.browser

import android.app.Application
import com.kaiser.rivet.agent.AgentToolCall
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class FirefoxRelayFeedbackJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private inner class Scenario {
        val token = FirefoxRelayProtocol.randomToken()
        val tokenId = "feedback-token"
        val key = FirefoxRelayProtocol.keyFromToken(token)
        val store = MemoryRelayStore(listOf(FirefoxPairing(
            tokenId, FirefoxRelayProtocol.encodeKey(key), "Firefox", 1L)))
        val server = FirefoxRelayServer(store, ports = listOf(0))
        lateinit var extension: TestFirefoxExtension
        var status: JsonObject = buildJsonObject {}
        var openCalls = 0
        var scriptResult: String = "{}"

        fun start(onOpen: () -> JsonObject = { buildJsonObject {} }): Scenario {
            server.start()
            val ready = CountDownLatch(1)
            extension = TestFirefoxExtension(server.port).connect { msg, ws ->
                when (msg.string("type")) {
                    "hello" -> {
                        val nonce = msg.string("nonce")!!
                        ws.send(buildJsonObject {
                            put("type", "auth"); put("protocol", 1); put("tokenId", tokenId)
                            put("clientNonce", "client-nonce")
                            put("proof", FirefoxRelayProtocol.authProof(key, "client-nonce", nonce))
                        }.toString())
                    }
                    "ready" -> ready.countDown()
                    "request" -> {
                        val id = msg.long("id")!!
                        val result = when (msg.string("method")) {
                            "status" -> status
                            "open" -> { openCalls++; onOpen() }
                            "script" -> buildJsonObject { put("result", scriptResult) }
                            else -> buildJsonObject {}
                        }
                        ws.send(buildJsonObject {
                            put("type", "response"); put("id", id); put("ok", true); put("result", result)
                        }.toString())
                    }
                }
            }
            assertTrue("relay did not connect", ready.await(3, TimeUnit.SECONDS))
            return this
        }

        fun close() {
            extension.close()
            server.close()
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.toLongOrNull()

    @Test fun statusSeparatesNoTabFromLoadedTabCapabilities() = runBlocking {
        val scenario = Scenario()
        scenario.status = buildJsonObject {
            put("alive", false); put("healthy", false); put("loading", false)
            put("tab_count", 0); put("viewport", buildJsonObject { put("width", 0); put("height", 0) })
        }
        scenario.start()
        try {
            val runner = FirefoxRelayRunner(app, FirefoxRelayLink(direct = scenario.server), "proj")
            val empty = JSONObject(runner.prepare(AgentToolCall("s0", "browser_status", "{}"))!!.execute().content)
            assertFalse(empty.getBoolean("alive"))
            assertFalse(empty.getBoolean("healthy"))
            assertFalse(empty.getBoolean("renderer_alive"))
            assertFalse(empty.getBoolean("reader_ready"))
            assertFalse(empty.getBoolean("reader_capable"))
            assertTrue(empty.getString("hint").contains("No agent tab"))
            assertEquals("none", empty.getJSONObject("viewport").getString("source"))

            scenario.status = buildJsonObject {
                put("alive", true); put("healthy", true); put("loading", false)
                put("tab_count", 1); put("url", "https://example.test/"); put("title", "Example")
                put("viewport", buildJsonObject { put("width", 800); put("height", 1200) })
            }
            val loaded = JSONObject(runner.prepare(AgentToolCall("s1", "browser_status", "{}"))!!.execute().content)
            assertTrue(loaded.getBoolean("alive"))
            assertTrue(loaded.getBoolean("healthy"))
            assertTrue(loaded.getBoolean("renderer_alive"))
            assertTrue(loaded.getBoolean("reader_ready"))
            assertTrue(loaded.getBoolean("reader_capable"))
            assertTrue(loaded.getBoolean("page_ready"))
            assertEquals(800, loaded.getJSONObject("viewport").getInt("width"))
            assertEquals(1200, loaded.getJSONObject("viewport").getInt("height"))
            assertEquals("renderer", loaded.getJSONObject("viewport").getString("source"))
        } finally {
            scenario.close()
        }
    }

    @Test fun captchaOpenFallsBackToDuckDuckGoAndPdfReadReturnsNote() = runBlocking {
        val scenario = Scenario()
        scenario.start {
            if (scenario.openCalls == 1) buildJsonObject {
                put("url", "https://www.google.com/sorry/index?q=rivet")
                put("title", "Sorry")
                put("dom", buildJsonObject {
                    put("url", "https://www.google.com/sorry/index?q=rivet")
                    put("title", "Sorry"); put("content_type", "text/html")
                    put("html", "<html><body>Our systems have detected unusual traffic from your computer network.</body></html>")
                })
                put("viewport", buildJsonObject { put("width", 800); put("height", 1200) })
            } else buildJsonObject {
                put("url", "https://html.duckduckgo.com/html/?q=rivet")
                put("title", "Rivet results")
                put("dom", buildJsonObject {
                    put("url", "https://html.duckduckgo.com/html/?q=rivet")
                    put("title", "Rivet results"); put("content_type", "text/html")
                    put("html", "<html><body><main><h1>Rivet results</h1><p>" +
                        "DuckDuckGo result for rivet. ".repeat(20) + "</p></main></body></html>")
                })
                put("viewport", buildJsonObject { put("width", 800); put("height", 1200) })
            }
        }
        try {
            val runner = FirefoxRelayRunner(app, FirefoxRelayLink(direct = scenario.server), "proj")
            val opened = JSONObject(runner.prepare(AgentToolCall("o1", "browser_open",
                """{"url":"https://www.google.com/search?q=rivet"}"""))!!.execute().content)
            assertTrue(opened.toString(), opened.getBoolean("search_fallback"))
            assertEquals("https://www.google.com/sorry/index?q=rivet", opened.getString("search_fallback_from"))
            assertEquals("https://html.duckduckgo.com/html/?q=rivet", opened.getString("url"))
            assertTrue(opened.getString("note").contains("DuckDuckGo"))
            assertEquals(2, scenario.openCalls)

            scenario.scriptResult = JSONObject().put("url", "https://example.test/paper.pdf")
                .put("title", "Paper").put("html", "").put("content_type", "application/pdf")
                .put("refs", org.json.JSONArray()).toString()
            val read = JSONObject(runner.prepare(AgentToolCall("r1", "browser_read", "{}"))!!.execute().content)
            assertTrue(read.getBoolean("pdf"))
            assertTrue(read.getString("text").startsWith("PDF document: Paper"))
            assertTrue(read.getString("note").contains("pypdf"))
            assertEquals("application/pdf", read.getString("content_type"))
        } finally {
            scenario.close()
        }
    }
}

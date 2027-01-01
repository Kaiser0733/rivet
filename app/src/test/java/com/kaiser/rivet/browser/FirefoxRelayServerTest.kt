package com.kaiser.rivet.browser

import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class MemoryRelayStore(initial: List<FirefoxPairing> = emptyList()) : FirefoxRelayStore {
    @Volatile
    var pairings: List<FirefoxPairing> = initial
        private set

    override fun load(): List<FirefoxPairing> = pairings

    override fun save(pairings: List<FirefoxPairing>) {
        this.pairings = pairings
    }
}

internal class TestFirefoxExtension(private val port: Int) {
    private val client = OkHttpClient.Builder().build()
    @Volatile var socket: WebSocket? = null
    @Volatile var closeCode: Int? = null
    @Volatile private var handler: (JsonObject, WebSocket) -> Unit = { _, _ -> }
    private val closed = CountDownLatch(1)

    fun connect(onMessage: (JsonObject, WebSocket) -> Unit = handler): TestFirefoxExtension {
        handler = onMessage
        val opened = CountDownLatch(1)
        val request = Request.Builder().url("ws://127.0.0.1:$port/ws").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened.countDown()

            override fun onMessage(webSocket: WebSocket, text: String) {
                handler(Json.parseToJsonElement(text).jsonObject, webSocket)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                closeCode = code
                runCatching { webSocket.close(1000, "ack") }
                closed.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (closeCode == null) closeCode = code
                closed.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.countDown()
            }
        })
        assertTrue("websocket did not open", opened.await(3, TimeUnit.SECONDS))
        return this
    }

    fun send(json: JsonObject) {
        assertTrue(checkNotNull(socket).send(json.toString()))
    }

    fun close() {
        socket?.close(1000, "done")
        client.dispatcher.executorService.shutdown()
    }

    fun awaitClosed() {
        assertTrue("websocket did not close", closed.await(3, TimeUnit.SECONDS))
    }
}

class FirefoxRelayServerTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun protocolMatchesTheWebExtensionVectors() {
        val key = FirefoxRelayProtocol.keyFromToken("fixture-token")
        assertEquals("0H-WPCu3o8x0qRDlHKAHWxlNpBKpNzeIHxBaVRVqmI8", FirefoxRelayProtocol.encodeKey(key))
        assertEquals("BzQMcq-FJVqPFOw_UqYUAM8tSQ2welveYEjvxnCgeN8",
            FirefoxRelayProtocol.authProof(key, "client-nonce", "server-nonce"))
        assertEquals("jEdLpJTPmXHAv2L1WB-BlBn98BsTGAPgRd0zTFWemtU",
            FirefoxRelayProtocol.pairedProof(key, "client-nonce", "server-nonce"))
        assertEquals("gveeljVNyNUM6uQHlJP-3ZVjsoSuSEFEhV98hBJGXHM",
            FirefoxRelayProtocol.readyProof(key, "client-nonce", "server-nonce"))
        assertEquals("ABCD-EFGH", FirefoxRelayProtocol.formatPairingCode("abcd-efgh"))
        assertEquals("1100-0000", FirefoxRelayProtocol.formatPairingCode("ILO0-0000"))
        assertEquals("", FirefoxRelayProtocol.normalizePairingCode("short"))
        assertFalse(FirefoxRelayProtocol.sameSecret("ABCD", "ABCE"))
    }

    @Test fun pairAuthenticateRequestAndRevoke() {
        val store = MemoryRelayStore()
        val server = FirefoxRelayServer(store, ports = listOf(0))
        server.start()
        try {
            assertTrue(server.state.port > 0)
            assertFalse(server.state.paired)
            val code = server.pairingCode()!!
            assertTrue(code.matches(Regex("[0-9A-Z]{4}-[0-9A-Z]{4}")))
            assertEquals(code, server.state.code)

            val clientNonce = FirefoxRelayProtocol.randomNonce()
            val pairLatch = CountDownLatch(1)
            var pairedToken: String? = null
            var pairedTokenId: String? = null
            val paired = TestFirefoxExtension(server.port).connect { msg, ws ->
                when (msg.string("type")) {
                    "hello" -> ws.send(buildJsonObject {
                        put("type", "pair")
                        put("protocol", 1)
                        put("code", code)
                        put("clientNonce", clientNonce)
                        put("client", "Firefox")
                    }.toString())
                    "paired" -> {
                        assertEquals(1L, msg.long("protocol"))
                        val token = msg.string("token")!!
                        val tokenId = msg.string("tokenId")!!
                        val key = FirefoxRelayProtocol.keyFromToken(token)
                        assertTrue(FirefoxRelayProtocol.sameSecret(
                            FirefoxRelayProtocol.pairedProof(key, clientNonce, msg.string("serverNonce")!!),
                            msg.string("proof")))
                        pairedToken = token
                        pairedTokenId = tokenId
                        pairLatch.countDown()
                    }
                    "request" -> ws.send(buildJsonObject {
                        put("type", "response")
                        put("id", msg.long("id")!!)
                        put("ok", true)
                        put("result", buildJsonObject {
                            put("alive", true)
                            put("url", "https://example.test/")
                            put("title", "Example")
                        })
                    }.toString())
                }
            }
            assertTrue("pairing did not finish", pairLatch.await(3, TimeUnit.SECONDS))
            assertNotNull(pairedToken)
            assertNotNull(pairedTokenId)
            assertTrue(server.state.paired)
            assertTrue(server.state.connected)
            assertTrue(server.pairingCode() == null)
            assertEquals(1, store.pairings.size)
            assertFalse("raw token must not be stored", store.pairings.single().key == pairedToken)
            assertEquals(FirefoxRelayProtocol.encodeKey(FirefoxRelayProtocol.keyFromToken(pairedToken!!)),
                store.pairings.single().key)

            val reply = server.execute("status", buildJsonObject {}, 3_000)
            assertTrue(reply.ok)
            assertEquals("Example", reply.body.string("title"))
            assertEquals("https://example.test/", reply.body.string("url"))

            server.revokeAll()
            assertFalse(server.state.paired)
            assertFalse(server.state.connected)
            assertTrue(store.pairings.isEmpty())
            assertTrue(server.pairingCode() != null)
            paired.awaitClosed()
            assertEquals(4006, paired.closeCode)
            paired.close()

            val rejected = TestFirefoxExtension(server.port).connect { msg, ws ->
                if (msg.string("type") == "hello") {
                    val key = FirefoxRelayProtocol.keyFromToken(pairedToken!!)
                    ws.send(buildJsonObject {
                        put("type", "auth")
                        put("protocol", 1)
                        put("tokenId", pairedTokenId!!)
                        put("clientNonce", FirefoxRelayProtocol.randomNonce())
                        put("proof", FirefoxRelayProtocol.authProof(key, "n", msg.string("nonce")!!))
                    }.toString())
                }
            }
            rejected.awaitClosed()
            assertEquals(4006, rejected.closeCode)
            rejected.close()
        } finally {
            server.close()
        }
    }

    @Test fun storedPairingReconnectsWithProofAndReadyVerification() {
        val token = FirefoxRelayProtocol.randomToken()
        val key = FirefoxRelayProtocol.keyFromToken(token)
        val tokenId = "fixture-token-id"
        val store = MemoryRelayStore(listOf(FirefoxPairing(
            tokenId, FirefoxRelayProtocol.encodeKey(key), "Firefox", 1L)))
        val server = FirefoxRelayServer(store, ports = listOf(0))
        server.start()
        try {
            val authNonce = FirefoxRelayProtocol.randomNonce()
            val readyLatch = CountDownLatch(1)
            var helloNonce: String? = null
            val client = TestFirefoxExtension(server.port).connect { msg, ws ->
                when (msg.string("type")) {
                    "hello" -> {
                        helloNonce = msg.string("nonce")
                        ws.send(buildJsonObject {
                            put("type", "auth")
                            put("protocol", 1)
                            put("tokenId", tokenId)
                            put("clientNonce", authNonce)
                            put("proof", FirefoxRelayProtocol.authProof(key, authNonce, helloNonce!!))
                        }.toString())
                    }
                    "ready" -> {
                        assertTrue(FirefoxRelayProtocol.sameSecret(
                            FirefoxRelayProtocol.readyProof(key, authNonce, helloNonce!!),
                            msg.string("proof")))
                        readyLatch.countDown()
                    }
                }
            }
            assertTrue("ready proof missing", readyLatch.await(3, TimeUnit.SECONDS))
            assertTrue(server.refreshState().connected)
            client.close()
        } finally {
            server.close()
        }
    }

    @Test fun healthEndpointAndOriginChecksKeepTheRelayLoopbackOnly() {
        val server = FirefoxRelayServer(MemoryRelayStore(), ports = listOf(0))
        server.start()
        try {
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                socket.getOutputStream().write("GET /health HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                    .toByteArray())
                val text = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(text.startsWith("HTTP/1.1 200 OK"))
                val body = text.substringAfter("\r\n\r\n")
                val health = json.parseToJsonElement(body).jsonObject
                assertEquals("rivet-firefox-relay", health.string("app"))
                assertEquals(1L, health.long("protocol"))
                assertFalse(body.contains("token"))
                assertFalse(body.contains(server.pairingCode().orEmpty()))
            }
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                socket.getOutputStream().write(("GET /ws HTTP/1.1\r\nHost: evil.example\r\n" +
                    "Origin: https://evil.example\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")
                    .toByteArray())
                val line = socket.getInputStream().bufferedReader().readLine()
                assertTrue(line, line.contains("403"))
            }
        } finally {
            server.close()
        }
    }

    @Test fun wrongPairingCodeClosesWithPairingFailureAndLeavesNoPairing() {
        val store = MemoryRelayStore()
        val server = FirefoxRelayServer(store, ports = listOf(0), codeTtlMs = 60_000)
        server.start()
        try {
            val client = TestFirefoxExtension(server.port).connect { msg, ws ->
                if (msg.string("type") == "hello") ws.send(buildJsonObject {
                    put("type", "pair"); put("protocol", 1); put("code", "0000-0000")
                    put("clientNonce", FirefoxRelayProtocol.randomNonce()); put("client", "Firefox")
                }.toString())
            }
            client.awaitClosed()
            assertEquals(4006, client.closeCode)
            assertFalse(server.state.paired)
            assertFalse(server.state.connected)
            assertTrue(store.pairings.isEmpty())
            client.close()
        } finally {
            server.close()
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.toLongOrNull()
}

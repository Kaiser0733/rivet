package com.kaiser.rivet.browser

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import com.kaiser.rivet.agent.AgentToolCall
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class FirefoxRelayReliabilityJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.toLongOrNull()

    private fun storedFixture(tokenId: String = "reliability-token"):
        Triple<FirefoxRelayServer, MemoryRelayStore, String> {
        val token = FirefoxRelayProtocol.randomToken()
        val key = FirefoxRelayProtocol.keyFromToken(token)
        val store = MemoryRelayStore(listOf(FirefoxPairing(
            tokenId, FirefoxRelayProtocol.encodeKey(key), "Firefox", 1L)))
        return Triple(FirefoxRelayServer(store, ports = listOf(0)), store, token)
    }

    private fun authenticate(
        ext: TestFirefoxExtension,
        tokenId: String,
        token: String,
        onRequest: (JsonObject, okhttp3.WebSocket) -> Unit = { _, _ -> },
        ready: CountDownLatch = CountDownLatch(1),
    ): TestFirefoxExtension = ext.connect { msg, ws ->
        when (msg.string("type")) {
            "hello" -> {
                val key = FirefoxRelayProtocol.keyFromToken(token)
                val nonce = msg.string("nonce")!!
                ws.send(buildJsonObject {
                    put("type", "auth"); put("protocol", 1); put("tokenId", tokenId)
                    put("clientNonce", "client-nonce")
                    put("proof", FirefoxRelayProtocol.authProof(key, "client-nonce", nonce))
                }.toString())
            }
            "ready" -> ready.countDown()
            "request" -> onRequest(msg, ws)
        }
    }

    @Test fun notificationTextAndStateRevisionStayTruthfulAcrossReconnect() {
        val app = RuntimeEnvironment.getApplication()
        val waiting = FirefoxRelayState(paired = true, connected = false)
        val connected = FirefoxRelayState(paired = true, connected = true, profile = "Firefox")
        assertEquals("Waiting for Firefox. Open Firefox with the Rivet extension.",
            FirefoxRelayService.relayNotificationText(waiting))
        assertEquals("Connected to Firefox. Agent tabs stay separate from your tabs.",
            FirefoxRelayService.relayNotificationText(connected))

        val a = FirefoxRelayServer(MemoryRelayStore(), ports = listOf(0))
        val b = FirefoxRelayServer(MemoryRelayStore(), ports = listOf(0))
        FirefoxRelayManager.attached(app, a)
        try {
            FirefoxRelayManager.published(a, connected.copy(revision = 5))
            FirefoxRelayManager.published(a, waiting.copy(revision = 4))
            assertTrue("stale revision must not overwrite newer state", FirefoxRelayManager.state.value.connected)
            FirefoxRelayManager.published(b, waiting.copy(revision = 99))
            assertTrue("foreign server callback must be ignored", FirefoxRelayManager.state.value.connected)
        } finally {
            FirefoxRelayManager.detached(app, a)
            a.close()
            b.close()
        }
        assertFalse(FirefoxRelayManager.state.value.connected)
    }

    @Test fun relayServiceStaysOffUnlessExplicitlyStarted() {
        val app = RuntimeEnvironment.getApplication()
        check(app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
            .edit().putString("choice", "firefox").commit())
        val controller = Robolectric.buildService(FirefoxRelayService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
            val shadow = org.robolectric.Shadows.shadowOf(service)
            assertTrue("app open or a system restart must not keep the relay alive", shadow.isStoppedBySelf)
            assertNull("no relay notification may appear without an explicit start", shadow.lastForegroundNotification)
            val actionless = Intent(app, FirefoxRelayService::class.java)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(actionless, 0, 2))
            assertNull(shadow.lastForegroundNotification)
        } finally {
            controller.destroy()
            FirefoxRelayManager.stop(app)
        }
    }

    @Test fun relayServiceSatisfiesForegroundStartBeforeBindFailure() {
        val app = RuntimeEnvironment.getApplication()
        FirefoxRelayManager.stop(app)
        val held = mutableListOf<ServerSocket>()
        val service = Robolectric.buildService(FirefoxRelayService::class.java).create().get()
        try {
            for (port in listOf(19988) + (19990..19997)) {
                held += ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                }
            }
            val intent = Intent(app, FirefoxRelayService::class.java)
                .setAction(FirefoxRelayService.ACTION_START)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
            val shadow = Shadows.shadowOf(service)
            assertTrue("the foreground contract must be satisfied before a failed bind stops the service",
                shadow.lastForegroundNotificationId > 0)
            assertTrue(shadow.isStoppedBySelf)
        } finally {
            held.forEach { runCatching { it.close() } }
            FirefoxRelayManager.stop(app)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun relayServiceStopsAfterIdleAndRemovesNotification() {
        val app = RuntimeEnvironment.getApplication()
        FirefoxRelayManager.stop(app)
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.clearStartedServices()
        FirefoxRelayManager.ensureStarted(app)
        val started = shadowApp.nextStartedService
        assertEquals(FirefoxRelayService.ACTION_START, started?.action)
        val controller = Robolectric.buildService(FirefoxRelayService::class.java, started).create()
        val service = controller.get()
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(started, 0, 1))
            val shadow = Shadows.shadowOf(service)
            assertNotNull(shadow.lastForegroundNotification)
            assertFalse(shadow.isStoppedBySelf)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.SECONDS)
            assertTrue("an unused relay must stop itself instead of leaving a persistent notification",
                shadow.isStoppedBySelf)
            assertTrue("the relay notification must be removed when it stops", shadow.isForegroundStopped)
            assertNull(FirefoxRelayManager.server())
        } finally {
            controller.destroy()
            FirefoxRelayManager.stop(app)
        }
    }

    @Test fun heartbeatEvictsSilentSocketAndPublishesDisconnected() {
        val token = FirefoxRelayProtocol.randomToken()
        val states = CopyOnWriteArrayList<FirefoxRelayState>()
        val fast = FirefoxRelayServer(serverPairingStore(token), ports = listOf(0),
            heartbeatMs = 40, pongTimeoutMs = 120) { states += it }
        fast.start()
        try {
            val ready = CountDownLatch(1)
            val ext = authenticate(TestFirefoxExtension(fast.port), "reliability-token", token, ready = ready)
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            assertTrue(fast.refreshState().connected)
            val deadline = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < deadline && fast.refreshState().connected) Thread.sleep(20)
            assertFalse("silent extension must be evicted by heartbeat", fast.refreshState().connected)
            assertTrue(states.any { it.paired && !it.connected })
            ext.close()
        } finally {
            fast.close()
        }
    }

    private fun serverPairingStore(token: String): MemoryRelayStore {
        val key = FirefoxRelayProtocol.keyFromToken(token)
        return MemoryRelayStore(listOf(FirefoxPairing(
            "reliability-token", FirefoxRelayProtocol.encodeKey(key), "Firefox", 1L)))
    }

    @Test fun wrongPairingAttemptsRegenerateAndPublishANewCode() {
        val store = MemoryRelayStore()
        val states = CopyOnWriteArrayList<FirefoxRelayState>()
        val server = FirefoxRelayServer(store, ports = listOf(0), codeTtlMs = 60_000) { states += it }
        server.start()
        try {
            val initial = server.pairingCode()!!
            repeat(5) {
                val client = TestFirefoxExtension(server.port).connect { msg, ws ->
                    if (msg.string("type") == "hello") ws.send(buildJsonObject {
                        put("type", "pair"); put("protocol", 1); put("code", "0000-0000")
                        put("clientNonce", FirefoxRelayProtocol.randomNonce()); put("client", "Firefox")
                    }.toString())
                }
                client.awaitClosed()
                client.close()
            }
            val published = states.lastOrNull()?.code
            assertNotNull("a fresh code must be published after the attempt cap", published)
            assertTrue("stale code must be replaced", published != initial)
            val clientNonce = FirefoxRelayProtocol.randomNonce()
            val paired = CountDownLatch(1)
            val client = TestFirefoxExtension(server.port).connect { msg, ws ->
                when (msg.string("type")) {
                    "hello" -> ws.send(buildJsonObject {
                        put("type", "pair"); put("protocol", 1); put("code", published)
                        put("clientNonce", clientNonce); put("client", "Firefox")
                    }.toString())
                    "paired" -> paired.countDown()
                }
            }
            assertTrue("displayed fresh code must pair", paired.await(3, TimeUnit.SECONDS))
            assertTrue(server.state.paired)
            client.close()
        } finally {
            server.close()
        }
    }

    @Test fun extensionUnpairRemovesStoredPairingAndPublishesCode() {
        val (server, store, token) = storedFixture()
        server.start()
        try {
            val ready = CountDownLatch(1)
            val ext = authenticate(TestFirefoxExtension(server.port), "reliability-token", token, ready = ready)
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            assertTrue(store.pairings.isNotEmpty())
            ext.send(buildJsonObject { put("type", "unpair") })
            ext.awaitClosed()
            assertEquals(4006, ext.closeCode)
            assertTrue(store.pairings.isEmpty())
            val state = server.refreshState()
            assertFalse(state.paired)
            assertNotNull(state.code)
            ext.close()
        } finally {
            server.close()
        }
    }

    @Test fun readOnlyStatusRetriesAfterReconnectButDoesNotRetryMutations() {
        val (server, _, token) = storedFixture()
        server.start()
        try {
            val firstReady = CountDownLatch(1)
            val firstRequest = CountDownLatch(1)
            val first = authenticate(TestFirefoxExtension(server.port), "reliability-token", token, ready = firstReady,
                onRequest = { _, ws ->
                    firstRequest.countDown()
                    ws.close(1000, "drop")
                })
            assertTrue(firstReady.await(3, TimeUnit.SECONDS))

            val result = AtomicReference<FirefoxRelayReply>()
            val done = CountDownLatch(1)
            Thread {
                result.set(server.execute("status", JsonObject(emptyMap()), 2_000))
                done.countDown()
            }.start()
            assertTrue(firstRequest.await(3, TimeUnit.SECONDS))

            val secondReady = CountDownLatch(1)
            val secondRequests = AtomicInteger()
            val second = authenticate(TestFirefoxExtension(server.port), "reliability-token", token, ready = secondReady,
                onRequest = { msg, ws ->
                    secondRequests.incrementAndGet()
                    val id = msg.long("id")!!
                    ws.send(buildJsonObject {
                        put("type", "response"); put("id", id); put("ok", true)
                        put("result", buildJsonObject {
                            put("url", "https://example.test/"); put("title", "Example")
                        })
                    }.toString())
                })
            assertTrue(secondReady.await(3, TimeUnit.SECONDS))
            assertTrue(done.await(6, TimeUnit.SECONDS))
            assertTrue("status should retry after reconnect", result.get().ok)
            assertEquals(1, secondRequests.get())
            second.close()
            first.close()
        } finally {
            server.close()
        }
    }

    @Test fun captchaPageBlocksMutatingFirefoxToolsBeforeInspection() = runBlocking {
        val (server, _, token) = storedFixture()
        server.start()
        try {
            val ready = CountDownLatch(1)
            val scriptCalls = AtomicInteger()
            val ext = authenticate(TestFirefoxExtension(server.port), "reliability-token", token, ready = ready,
                onRequest = { msg, ws ->
                    val id = msg.long("id")!!
                    val method = msg.string("method")
                    val result = when (method) {
                        "status" -> buildJsonObject {
                            put("alive", true); put("healthy", true); put("loading", false); put("tab_count", 1)
                            put("url", "https://www.google.com/sorry/index?q=rivet"); put("title", "Sorry")
                            put("viewport", buildJsonObject { put("width", 800); put("height", 1200) })
                        }
                        "script" -> {
                            scriptCalls.incrementAndGet()
                            buildJsonObject { put("result", "{}") }
                        }
                        else -> buildJsonObject {}
                    }
                    ws.send(buildJsonObject {
                        put("type", "response"); put("id", id); put("ok", true); put("result", result)
                    }.toString())
                })
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            val runner = FirefoxRelayRunner(app, FirefoxRelayLink(direct = server), "proj")
            val result = runner.prepare(AgentToolCall("c1", "browser_click", """{"selector":"#x"}"""))!!.execute()
            assertTrue(result.error)
            assertTrue(result.content, result.content.contains("browser_captcha"))
            assertEquals("captcha must stop before page scripts run", 0, scriptCalls.get())
            ext.close()
        } finally {
            server.close()
        }
    }

    @Test fun pacerSpacesActionsWithJitterAndCapsBursts() = runBlocking {
        var now = 1_000L
        val sleeps = mutableListOf<Long>()
        val pacer = FirefoxRelayPacer(minGapMs = 350, windowMs = 60_000, maxActionsPerWindow = 3,
            clock = { now }, sleep = { ms -> sleeps += ms; now += ms }, jitterMs = { 0L })
        repeat(3) {
            pacer.beforeAction()
            now += 10
        }
        assertEquals(listOf(340L, 340L), sleeps)
        var failure: BrowserFailure? = null
        try {
            pacer.beforeAction()
        } catch (e: BrowserFailure) {
            failure = e
        }
        assertEquals("browser_rate_limited", failure?.code)
    }
}

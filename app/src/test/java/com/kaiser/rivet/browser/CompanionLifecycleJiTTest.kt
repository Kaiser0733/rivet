package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class CompanionLifecycleJiTTest {
    private lateinit var app: Application

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
    }

    @After fun tearDown() {
        runCatching { Dispatchers.resetMain() }
    }

    private class FakeBridge(
        private val replyConnect: Boolean = true,
    ) : IRivetBrowser.Stub() {
        val channel = UUID.randomUUID()
        var connects = 0
        var commands = 0
        var opens = 0
        var openFailures = 0
        var holdOpen = false
        var connectSilent = 0
        var events: IBrowserClientEvents? = null

        private val statusBody = JSONObject()
            .put("alive", true).put("healthy", true).put("owner", "user")
            .put("user_driving", true).put("agent_driving", false)
            .put("url", "https://example.test/").put("title", "Example")
            .put("loading", false).put("paused", false).put("private_page", false)
            .put("tab_count", 1)
            .put("viewport", JSONObject().put("width", 1080).put("height", 2400))

        private val openBody = JSONObject()
            .put("url", "https://example.test/").put("title", "Example")
            .put("notice", "ready")
            .put("viewport", JSONObject().put("width", 1080).put("height", 2400))
            .put("dom", JSONObject()
                .put("html", "<html><body><article><p>Hello page</p></article></body></html>")
                .put("refs", org.json.JSONArray()))

        override fun connect(version: Int, features: Int, clientHi: Long, clientLo: Long, events: IBrowserClientEvents?) {
            connects++
            this.events = events
            if (!replyConnect) return
            if (connectSilent > 0) {
                connectSilent--
                return
            }
            events?.connected(version, features, clientHi, clientLo,
                channel.mostSignificantBits, channel.leastSignificantBits)
        }

        override fun status(channelHi: Long, channelLo: Long, sequence: Long) {}

        override fun command(channelHi: Long, channelLo: Long, sequence: Long, op: String?, argsJson: String?) {
            commands++
            when (op) {
                "status" -> events?.reply(channelHi, channelLo, sequence, true, "", statusBody.toString())
                "open" -> {
                    opens++
                    if (holdOpen) return
                    if (openFailures > 0) {
                        openFailures--
                        events?.reply(channelHi, channelLo, sequence, false, "browser_load_failed",
                            JSONObject().put("detail", "Rivet Browser couldn't start loading that page.").toString())
                    } else {
                        events?.reply(channelHi, channelLo, sequence, true, "", openBody.toString())
                    }
                }
                else -> return
            }
        }
    }

    private class FakePlatform(
        var verify: BrowserLink = BrowserLink.READY,
        var binder: IBinder? = null,
        var startResult: Boolean = true,
        var bindResult: Boolean = true,
        var runningProbe: Boolean = false,
    ) : CompanionPlatform {
        override val bridge = ComponentName(
            "com.kaiser.rivet.browser",
            "com.kaiser.rivet.browser.companion.ipc.BrowserBridgeService",
        )
        var starts = 0
        var binds = 0
        var unbinds = 0
        var connection: ServiceConnection? = null

        override fun verify() = verify
        override fun startCompanion(): Boolean {
            starts++
            return startResult
        }

        override fun bind(connection: ServiceConnection, autoCreate: Boolean): Boolean {
            binds++
            if (!bindResult) return false
            this.connection = connection
            if (autoCreate) {
                val service = binder ?: return false
                connection.onServiceConnected(bridge, service)
            } else if (runningProbe) {
                binder?.let { connection.onServiceConnected(bridge, it) }
            }
            return true
        }

        override fun unbind(connection: ServiceConnection) {
            unbinds++
            if (this.connection === connection) this.connection = null
        }

        override fun isPeer(uid: Int) = true
        override suspend fun probeRunning() = runningProbe
    }

    private fun link(platform: FakePlatform, handshakeMs: Long = 400) =
        CompanionDrivingLink(app, platform, handshakeTimeoutMs = handshakeMs)

    @Test fun androidPlatformWakesLauncherWithoutClearingTask() {
        val platform = AndroidCompanionPlatform(app)
        assertTrue(platform.startCompanion())
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertTrue(started.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals("com.kaiser.rivet.browser", started.component?.packageName)
        assertEquals("com.kaiser.rivet.browser.companion.BrowserActivity", started.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(0, started.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }

    @Test fun browserStatusReportsNotInstalledState() = runBlocking {
        val runner = CompanionBrowserRunner(app, CompanionDrivingLink(app), "project")
        val result = requireNotNull(runner.prepare(AgentToolCall("s1", "browser_status", "{}"))).execute()
        assertTrue(result.content, result.error)
        assertTrue(result.content, "\"error\":\"browser_companion_missing\"" in result.content)
        assertTrue(result.content, "\"companion_state\":\"not_installed\"" in result.content)
        assertTrue(result.content, "\"installed\":false" in result.content)
    }

    @Test fun toolStartsCompanionThenReusesLiveChannel() = runBlocking {
        val bridge = FakeBridge()
        val platform = FakePlatform(binder = bridge)
        val link = link(platform)

        val first = link.execute("status", JSONObject())
        assertTrue(first.body.toString(), first.ok)
        assertEquals(1, platform.starts)
        assertEquals(1, bridge.connects)

        val second = link.execute("status", JSONObject())
        assertTrue(second.body.toString(), second.ok)
        assertEquals("live companion must not be restarted", 1, platform.starts)
        assertEquals("live companion must not be rebound", 1, platform.binds)
        assertEquals(1, bridge.connects)
    }

    @Test fun blockedStartReportsExactAllowanceOnce() = runBlocking {
        val bridge = FakeBridge()
        val platform = FakePlatform(binder = bridge, startResult = false)
        val link = link(platform)

        val result = link.execute("open", JSONObject().put("url", "https://example.test/"))
        assertFalse(result.ok)
        assertEquals("browser_companion_start_blocked", result.code)
        val detail = result.body.optString("detail")
        assertTrue(detail, "Android blocked Rivet from starting Rivet Browser" in detail)
        assertTrue(detail, "Allow Rivet to open new windows" in detail)
        assertTrue(detail, "battery restrictions" in detail)
        assertEquals("start must be attempted once per tool call", 1, platform.starts)
        assertEquals(0, platform.binds)
        assertEquals(0, bridge.connects)
    }

    @Test fun killedCompanionFailsPendingActionAndNextCallRecovers() = runBlocking {
        val firstBridge = FakeBridge().apply { holdOpen = true }
        val platform = FakePlatform(binder = firstBridge)
        val link = link(platform, handshakeMs = 1_000)
        val connection = run {
            // Establish the channel with status, then leave an open command pending.
            assertTrue(link.execute("status", JSONObject()).ok)
            requireNotNull(platform.connection)
        }
        val killer = launch(Dispatchers.Default) {
            delay(120)
            connection.onServiceDisconnected(platform.bridge)
        }
        val result = link.execute("open", JSONObject().put("url", "https://example.test/"), timeoutMs = 5_000)
        killer.join()
        assertFalse(result.ok)
        assertEquals("browser_companion_offline", result.code)
        assertTrue("disconnect must unbind the dead service", platform.unbinds >= 1)

        val secondBridge = FakeBridge()
        platform.binder = secondBridge
        val recovered = link.execute("status", JSONObject())
        assertTrue(recovered.body.toString(), recovered.ok)
        assertEquals(2, platform.starts)
        assertEquals(1, secondBridge.connects)
    }

    @Test fun statusReportsInstalledNotRunningRunningAndConnected() = runBlocking {
        val bridge = FakeBridge()
        val platform = FakePlatform(binder = bridge, runningProbe = false)
        val link = link(platform)

        val notRunning = link.statusReport()
        assertEquals("installed_not_running", notRunning.state)
        assertTrue(notRunning.installed)
        assertFalse(notRunning.running)
        assertFalse(notRunning.connected)
        assertEquals("status must not start the companion", 0, platform.starts)

        platform.runningProbe = true
        val running = link.statusReport()
        assertEquals("running", running.state)
        assertTrue(running.running)
        assertFalse(running.connected)
        assertEquals(0, platform.starts)

        val runner = CompanionBrowserRunner(app, link, "project")
        val runningTool = requireNotNull(runner.prepare(AgentToolCall("s2", "browser_status", "{}"))).execute()
        assertFalse(runningTool.content, runningTool.error)
        assertTrue(runningTool.content, "\"companion_state\":\"running\"" in runningTool.content)
        assertTrue(runningTool.content, "running but not connected yet" in runningTool.content)
        assertFalse(runningTool.content, "replied and can take agent tasks" in runningTool.content)

        assertTrue(link.execute("status", JSONObject()).ok)
        val connected = link.statusReport()
        assertEquals("connected", connected.state)
        assertTrue(connected.running)
        assertTrue(connected.connected)
        val connectedTool = requireNotNull(runner.prepare(AgentToolCall("s3", "browser_status", "{}"))).execute()
        assertFalse(connectedTool.content, connectedTool.error)
        assertTrue(connectedTool.content, "\"companion_state\":\"connected\"" in connectedTool.content)
    }

    @Test fun statusToolReportsInstalledNotRunningWithoutStarting() = runBlocking {
        val platform = FakePlatform(binder = FakeBridge(), runningProbe = false)
        val link = link(platform)
        val runner = CompanionBrowserRunner(app, link, "project")
        val result = requireNotNull(runner.prepare(AgentToolCall("s1", "browser_status", "{}"))).execute()
        assertFalse(result.content, result.error)
        assertTrue(result.content, "\"companion_state\":\"installed_not_running\"" in result.content)
        assertTrue(result.content, "\"running\":false" in result.content)
        assertEquals(0, platform.starts)
    }

    @Test fun handshakeTimeoutIsClearAndNeverHangs() = runBlocking {
        val bridge = FakeBridge(replyConnect = false)
        val platform = FakePlatform(binder = bridge)
        val link = link(platform, handshakeMs = 200)
        val started = System.currentTimeMillis()
        val result = link.execute("status", JSONObject())
        val elapsed = System.currentTimeMillis() - started
        assertFalse(result.ok)
        assertEquals("browser_companion_timeout", result.code)
        assertTrue(result.body.optString("detail"), "didn't finish starting in time" in result.body.optString("detail"))
        assertTrue("timeout took ${elapsed}ms", elapsed < 3_000)
        assertTrue(platform.unbinds >= 1)
    }

    @Test fun oldStatusOnlyCompanionTimeoutReportsUpdate() = runBlocking {
        val bridge = FakeBridge(replyConnect = false)
        val platform = FakePlatform(binder = bridge)
        val link = CompanionDrivingLink(app, platform, handshakeTimeoutMs = 200,
            legacyStatusProbe = { BrowserLink.READY })
        val result = link.execute("status", JSONObject())
        assertFalse(result.ok)
        assertEquals("browser_companion_update", result.code)
        assertTrue(result.body.optString("detail"), "needs an update" in result.body.optString("detail"))
        assertTrue(platform.unbinds >= 1)
    }

    @Test fun toolWakesCompanionAfterStatusLinkConnected() = runBlocking {
        val bridge = FakeBridge()
        val platform = FakePlatform(binder = bridge, runningProbe = true)
        val link = link(platform)

        assertEquals(BrowserLink.READY, link.statusLink())
        assertEquals("status probe must not launch the window", 0, platform.starts)

        val result = link.execute("status", JSONObject())
        assertTrue(result.body.toString(), result.ok)
        assertEquals("a browser tool must wake the window even when status connected", 1, platform.starts)
    }

    @Test fun blockedWakeWhileLinkLiveReportsAllowance() = runBlocking {
        val bridge = FakeBridge()
        val platform = FakePlatform(binder = bridge, runningProbe = true)
        val link = link(platform)
        assertEquals(BrowserLink.READY, link.statusLink())

        platform.startResult = false
        val result = link.execute("status", JSONObject())
        assertFalse(result.ok)
        assertEquals("browser_companion_start_blocked", result.code)
        assertTrue(result.body.optString("detail"), "Allow Rivet to open new windows" in result.body.optString("detail"))
        assertEquals(1, platform.starts)
    }

    @Test fun openRetriesWhileCompanionWindowAttaches() = runBlocking {
        val bridge = FakeBridge().apply { openFailures = 2 }
        val platform = FakePlatform(binder = bridge)
        val link = link(platform)
        val runner = CompanionBrowserRunner(app, link, "project")

        val result = requireNotNull(runner.prepare(AgentToolCall("s1", "browser_open",
            """{"url":"https://example.test/"}"""))).execute()
        assertFalse(result.content, result.error)
        assertTrue(result.content, "https://example.test/" in result.content)
        assertEquals("open must retry until the window is attached", 3, bridge.opens)
        assertTrue(platform.starts >= 1)
    }

    @Test fun coldStartRetriesUntilTheCompanionConnects() = runBlocking {
        val bridge = FakeBridge().apply { connectSilent = 1 }
        val platform = FakePlatform(binder = bridge)
        val link = link(platform, handshakeMs = 150)

        val result = link.execute("status", JSONObject())
        assertTrue(result.body.toString(), result.ok)
        assertTrue("wake must be retried", platform.starts >= 2)
        assertTrue("bind must be retried", platform.binds >= 2)
        assertEquals(2, bridge.connects)
    }

    @Test fun openThatNeverAttachesReportsStartFailure() = runBlocking {
        val bridge = FakeBridge().apply { openFailures = 100_000 }
        val platform = FakePlatform(binder = bridge)
        val link = link(platform)
        val runner = CompanionBrowserRunner(app, link, "project", openWakeWindowMs = 150)

        val result = requireNotNull(runner.prepare(AgentToolCall("s1", "browser_open",
            """{"url":"https://example.test/"}"""))).execute()
        assertTrue(result.error)
        assertTrue(result.content, "browser_companion_timeout" in result.content)
        assertTrue(result.content, "didn't finish starting in time" in result.content)
        assertTrue(result.content, "browser_load_failed" !in result.content)
    }
}

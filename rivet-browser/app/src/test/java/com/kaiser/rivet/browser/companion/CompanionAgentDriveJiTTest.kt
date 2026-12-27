package com.kaiser.rivet.browser.companion

import android.os.Looper
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.AgentBrowserPort
import com.kaiser.rivet.browser.companion.engine.AgentShot
import com.kaiser.rivet.browser.companion.engine.BrowserDocument
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.companion.ipc.BrowserEndpoint
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompanionAgentDriveJiTTest {
    private class FakeHooks : AgentBrowserPort {
        val scripts = mutableListOf<String>()
        val pending = mutableListOf<Pair<String, (String?) -> Unit>>()
        var nextResult: String? = "{\"ok\":true}"
        var autoReply = true
        var clearStorageCalls = 0

        override fun evalJs(script: String, mainWorld: Boolean, completed: (String?) -> Unit) {
            scripts.add(script)
            if (autoReply) completed(nextResult) else pending.add(script to completed)
        }

        override fun keyEvent(keyCode: Int, metaState: Int, action: String, holdMs: Int, completed: (Boolean) -> Unit) {
            completed(true)
        }

        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, completed: (Boolean) -> Unit) = completed(true)

        override fun screenshot(maxWidth: Int, completed: (AgentShot?) -> Unit) =
            completed(AgentShot(800, 600, "d2VicA=="))

        override fun clearSiteData(completed: (Boolean) -> Unit) {
            clearStorageCalls++
            completed(true)
        }

        override fun viewportSize() = 1080 to 1920
    }

    private fun drainMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun publicPage(browser: ManualBrowser) = BrowserPage(
        browser.slot, UUID.randomUUID(), 2L, UUID.randomUUID(), PageClass.PUBLIC)

    private fun settledBrowser(control: BrowserControl, port: InertPort): ManualBrowser {
        val browser = ManualBrowser(control, port)
        browser.go("https://example.com/")
        browser.settled(port.load, publicPage(browser),
            BrowserAddressPolicy.web("https://example.com/"), setOf(History.RELOAD))
        return browser
    }

    @Test fun userCanNavigateWhileAnAgentCommandIsRunning() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = settledBrowser(control, port)
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = FakeHooks().apply { autoReply = false }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"document.title\"}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.pending.size)

        browser.go("https://second.example/")
        val doc = BrowserDocument(browser, checkNotNull(port.active))
        doc.begin(port.load)
        doc.start()
        assertTrue(doc.location("https://second.example/"))
        doc.stop(true)
        assertEquals("https://second.example/", browser.address)
        assertEquals(2, port.requests.size)

        hooks.pending.removeAt(0).second("{\"title\":\"Example\"}")
        drainMain()
        assertEquals(1, replies.size)
        assertTrue(replies.single().ok)
        assertFalse(replies.single().body.contains("user_driving"))
        assertTrue(replies.single().body.contains("Example"))
        driver.submit("status", "{}") { replies.add(it) }
        drainMain()
        val current = JSONObject(replies.last().body)
        assertEquals("https://second.example/", current.optString("url"))
        driver.close()
    }

    @Test fun statusHasNoOwnershipOrPauseFields() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = settledBrowser(control, port)
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val driver = CompanionAgentDriver(channel, control, browser, FakeHooks())
        val replies = mutableListOf<DriverReply>()
        driver.submit("status", "{}") { replies.add(it) }
        drainMain()
        val body = JSONObject(replies.single().body)
        assertFalse(body.has("user_driving"))
        assertFalse(body.has("agent_driving"))
        assertFalse(body.has("owner"))
        assertFalse(body.has("paused"))
        assertFalse(body.has("can_resume"))
        assertTrue(body.optBoolean("alive"))
        assertFalse(body.optBoolean("private_page"))
        driver.close()
    }

    @Test fun cancellingAnAgentCommandStopsTheActiveReplyAndLateDataNeverLeaks() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = settledBrowser(control, port)
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = FakeHooks().apply { autoReply = false }
        val driver = CompanionAgentDriver(channel, control, browser, hooks)
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"secret\"}") { replies.add(it) }
        drainMain()
        driver.submit("cancel", "{}") { }
        drainMain()
        assertEquals(1, replies.size)
        assertFalse(replies.single().ok)
        assertEquals("browser_stopped", replies.single().code)
        hooks.pending.removeAt(0).second("{\"secret\":\"page-text\"}")
        drainMain()
        assertEquals("late reply must not reach the model", 1, replies.size)
        driver.close()
    }

    @Test fun privatePageStillRefusesAgentCommands() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = ManualBrowser(control, port)
        browser.go("https://accounts.example/")
        val page = publicPage(browser).copy(privacy = PageClass.AUTH)
        browser.settled(port.load, page, BrowserAddressPolicy.web("https://accounts.example/"), emptySet())
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val driver = CompanionAgentDriver(channel, control, browser, FakeHooks())
        val replies = mutableListOf<DriverReply>()
        driver.submit("script", "{\"script\":\"document.title\"}") { replies.add(it) }
        drainMain()
        assertFalse(replies.single().ok)
        assertEquals("browser_private_tab", replies.single().code)
        driver.close()
    }

    @Test fun cancellingWithNoAgentWorkLeavesAUserLoadAlone() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = ManualBrowser(control, port)
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val driver = CompanionAgentDriver(channel, control, browser, FakeHooks())
        browser.go("https://example.com/")
        assertTrue(browser.loading)
        val requests = port.requests.size
        driver.submit("cancel", "{}") { }
        drainMain()
        assertTrue("a user navigation must keep loading", browser.loading)
        assertEquals(requests, port.requests.size)
        assertEquals(ManualBrowser.Notice.BUSY, browser.notice)
        driver.close()
    }

    private class Pipe(private val target: android.os.IBinder) : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int) =
            target.transact(code, data, reply, flags)
    }

    private fun <T> await(queue: LinkedBlockingQueue<T>): T {
        repeat(200) {
            drainMain()
            queue.poll(25, TimeUnit.MILLISECONDS)?.let { return it }
        }
        fail("Timed out waiting for bridge reply")
        throw IllegalStateException()
    }

    @Test fun endpointDeliversDrivingCommandsOnlyForDrivingFeatureAndConfirmedChannel() {
        val control = BrowserControl()
        val port = InertPort()
        val browser = settledBrowser(control, port)
        val hooks = FakeHooks()
        val replies = LinkedBlockingQueue<DriverReply>()
        val channels = LinkedBlockingQueue<UUID>()
        val callback = object : IBrowserClientEvents.Stub() {
            override fun connected(version: Int, features: Int, clientHi: Long, clientLo: Long,
                                   channelHi: Long, channelLo: Long) {
                channels.offer(UUID(channelHi, channelLo))
            }
            override fun state(channelHi: Long, channelLo: Long, sequence: Long, code: Int) {}
            override fun reply(channelHi: Long, channelLo: Long, sequence: Long, ok: Boolean,
                               code: String, body: String) {
                replies.offer(DriverReply(ok, code, body))
            }
        }
        val endpoint = BrowserEndpoint(control, driverFactory = { channel ->
            CompanionAgentDriver(channel, control, browser, hooks)
        }, isRivet = { true })
        val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
        try {
            ShadowBinder.setCallingUid(12001)
            service.connect(BrowserWire.VERSION, BrowserWire.FEATURES, 1L, 2L, callback)
            val channel = await(channels)
            // A command on an unknown channel never runs; the real channel self-attaches on command.
            service.command(999L, 888L, 1L, "status", "{}")
            Thread.sleep(100)
            drainMain()
            assertTrue(replies.isEmpty())

            service.command(channel.mostSignificantBits, channel.leastSignificantBits, 1L, "status", "{}")
            val first = await(replies)
            assertTrue(first.body, first.ok)
            assertTrue(first.body.contains("\"mode\":\"companion\""))

            // Replayed sequence number is dropped, never re-executed.
            service.command(channel.mostSignificantBits, channel.leastSignificantBits, 1L, "status", "{}")
            Thread.sleep(100)
            drainMain()
            assertTrue(replies.isEmpty())
        } finally {
            ShadowBinder.setCallingUid(android.os.Process.myUid())
            endpoint.close()
        }
    }
}

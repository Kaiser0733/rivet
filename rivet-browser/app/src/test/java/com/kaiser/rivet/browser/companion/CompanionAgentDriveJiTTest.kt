package com.kaiser.rivet.browser.companion

import android.os.Looper
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

        override fun evalJs(script: String, completed: (String?) -> Unit) {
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

    @Test fun sharedProcessControlAllowsAgentDrivingAndBrandedHandBack() {
        assertFalse(BrowserProcess.control.statusOnly)
        val port = InertPort()
        val browser = ManualBrowser(BrowserProcess.control, port)
        assertFalse(browser.personalOnly)
        assertEquals("Hand browser to Rivet",
            RuntimeEnvironment.getApplication().getString(R.string.hand_back))
    }

    @Test fun publicPageTransitionDuringAgentDrivingDoesNotRevokeTheLease() {
        val control = BrowserControl().apply { hold(false) }
        val page = BrowserPage(UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID(), PageClass.PUBLIC)
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        control.observe(page)
        val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val lease = control.fullSnapshot(control.offer(channel, task, page)!!, page)!!
        val moved = page.copy(document = UUID.randomUUID(), revision = 2L)
        assertNull(control.observe(moved))
        assertEquals(BrowserWire.State.WATCH, control.state())
        assertTrue(control.export(lease) { })
    }

    @Test fun committedPublicPageInAgentCapableBrowserSettlesPublicInsteadOfPersonal() {
        val control = BrowserControl().apply { hold(false) }
        val port = InertPort()
        val browser = ManualBrowser(control, port)
        browser.go("https://news.example/start")
        val doc = BrowserDocument(browser, port.active!!)
        doc.begin(port.load)
        doc.start()
        assertTrue(doc.location("https://news.example/final"))
        doc.stop(true)
        assertEquals(ManualBrowser.Notice.READY, browser.notice)
        assertEquals("https://news.example/final", browser.address)
    }

    @Test fun takeControlMidActionWinsAndLateRendererReplyNeverReachesModel() {
        val control = BrowserControl().apply { hold(false) }
        val livePort = InertPort()
        val liveBrowser = ManualBrowser(control, livePort)
        liveBrowser.go("https://example.com/")
        liveBrowser.settled(livePort.load, publicPage(liveBrowser),
            BrowserAddressPolicy.web("https://example.com/"), setOf(History.RELOAD))
        val channel = UUID.randomUUID()
        assertTrue(control.attach(channel))
        val hooks = FakeHooks().apply { autoReply = false }
        val active = CompanionAgentDriver(channel, control, liveBrowser, hooks)
        val replies = mutableListOf<DriverReply>()
        active.submit("script", "{\"script\":\"document.title\"}") { replies.add(it) }
        drainMain()
        assertEquals(1, hooks.pending.size)

        liveBrowser.take()
        drainMain()
        livePort.barriers.toList().forEach { it() }
        drainMain()
        assertTrue(control.humanInputAllowed())

        val stale = hooks.pending.removeAt(0).second
        stale("{\"secret\":\"page-text-after-take\"}")
        drainMain()
        assertEquals(1, replies.size)
        assertTrue(replies.single().userDriving)
        assertFalse(replies.single().body.contains("secret"))
        active.close()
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
        val control = BrowserControl().apply { hold(false) }
        val port = InertPort()
        val browser = ManualBrowser(control, port)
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
        val endpoint = BrowserEndpoint(control, { true }, driverFactory = { channel ->
            CompanionAgentDriver(channel, control, browser, hooks)
        }, drainRevocation = { ticket -> control.fenced(ticket); Unit })
        val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
        try {
            ShadowBinder.setCallingUid(12001)
            service.connect(BrowserWire.VERSION, BrowserWire.FEATURES, 1L, 2L, callback)
            val channel = await(channels)
            // Command before status confirmation never runs.
            service.command(channel.mostSignificantBits, channel.leastSignificantBits, 1L, "status", "{}")
            drainMain()
            Thread.sleep(100)
            drainMain()
            assertTrue(replies.isEmpty())

            service.status(channel.mostSignificantBits, channel.leastSignificantBits, 1L)
            Thread.sleep(100)
            drainMain()
            assertEquals(channel, control.attachedChannel())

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

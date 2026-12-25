package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.Navigation
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.ipc.BrowserWire.State
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class BrowserChromeTest {
    private val port = InertPort()
    private val control = BrowserControl()
    private val session = ManualBrowser(control, port)
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var mounted: BrowserChrome? = null
    private val screen: BrowserChrome get() = mounted ?: mount()
    private fun mount() = BrowserChrome(activity, session).also { activity.setContentView(it); mounted = it }
    private val input get() = screen.walk().filterIsInstance<EditText>().single()
    private val channel = UUID.randomUUID()
    private val task = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    private val site = BrowserAddressPolicy.commit("news.example")!!

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walk())
    }

    private fun button(label: Int) = screen.walk().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }

    private fun displays(label: Int) = screen.walk().filterIsInstance<TextView>()
        .any { it.visibility == View.VISIBLE && it.text.toString() == activity.getString(label) }

    private fun watch(): BrowserPage {
        control.hold(false)
        check(control.attach(channel))
        input.setText("news.example")
        button(R.string.go).performClick()
        val page = BrowserPage(session.slot, UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
        session.settled(port.load, page, site, History.entries.toSet())
        val ticket = checkNotNull(control.offer(channel, task, page))
        checkNotNull(control.fullSnapshot(ticket, page))
        screen.render()
        return page
    }

    @Test fun undeclaredActivityHasSecureInertChromeAndIgnoresLaunchData() {
        val intent = Intent().putExtra("address", "ignored.example").putExtra("watch", true)
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, intent).setup()
        val target = controller.get()
        assertTrue(target.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val widgets = target.window.decorView.walk().filterIsInstance<TextView>().toList()
        assertTrue(widgets.any { it.text.toString() == target.getString(R.string.unavailable) })
        assertFalse(widgets.filterIsInstance<EditText>().single().isEnabled)
        assertFalse(widgets.any { it.text.toString().contains("ignored.example") })
        controller.destroy()
    }

    @Test fun oneImeCommitNoTypingRequestNoDomainFallbackOrReload() {
        input.setText("rain in Pune")
        assertTrue(port.requests.isEmpty())
        input.onEditorAction(EditorInfo.IME_ACTION_GO)
        val go = port.requests.single() as Navigation.Go
        assertEquals("https://www.google.com/search?q=rain+in+Pune", go.target.address)
        session.settled(port.load, null, null, emptySet())
        assertTrue(displays(R.string.failed))
        assertFalse(button(R.string.reload).isEnabled)
        assertFalse(screen.back())
        assertEquals(1, port.requests.size)
        input.setText("bad.example:99999")
        button(R.string.go).performClick()
        assertTrue(displays(R.string.invalid))
        assertEquals(1, port.requests.size)
    }

    @Test fun watchBlocksStaleButtonAndImeThenTakesAndReturnsOnTheSameVisit() {
        val page = watch()
        val oldVisit = port.active
        val go = button(R.string.go)
        assertTrue(displays(R.string.watch))
        assertFalse(go.isEnabled)
        assertFalse(input.isEnabled)
        assertFalse(screen.back())
        input.setText("blocked.example")
        input.onEditorAction(EditorInfo.IME_ACTION_GO)
        go.performClick()
        button(R.string.new_tab).performClick()
        assertEquals(1, port.requests.size)
        assertEquals(1, session.count)

        button(R.string.take).performClick()
        assertTrue(displays(R.string.revoking))
        assertFalse(input.isEnabled)
        assertEquals(View.GONE, button(R.string.hand_back).visibility)
        port.barriers.single().invoke()
        assertTrue(input.isEnabled)
        assertTrue(displays(R.string.paused))
        button(R.string.hand_back).performClick()
        assertTrue(displays(R.string.handing_back))
        assertFalse(screen.back())
        port.snapshots.single().invoke(page)
        assertEquals(State.WATCH, control.state())
        assertTrue(displays(R.string.watch))
        assertSame(oldVisit, port.active)
        assertEquals(1, port.requests.size)
        assertEquals(1, port.opened)
    }

    @Test fun ownershipActionsShareTheMainChromeAcrossTwoHandoffsAndReopen() {
        val page = watch()
        val density = activity.resources.displayMetrics.density
        fun px(dp: Int) = (density * dp).toInt()
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(px(dp), View.MeasureSpec.EXACTLY)
        fun bounds(id: Int): Rect {
            screen.measure(exact(360), exact(800))
            screen.layout(0, 0, px(360), px(800))
            val target = button(id)
            assertTrue(target.isShown)
            assertTrue(target.height >= px(48))
            return Rect(0, 0, target.width, target.height).apply {
                screen.offsetDescendantRectToMyCoords(target, this)
            }
        }
        val visit = port.active
        repeat(2) { pass ->
            assertEquals("Take control", button(R.string.take).text.toString())
            assertTrue("Take control visible in main chrome before opening More", bounds(R.string.take).bottom < px(160))
            assertFalse(button(R.string.hand_back).isShown)
            button(R.string.take).performClick()
            port.barriers.last().invoke()
            assertFalse(button(R.string.take).isShown)
            assertEquals("Hand browser to Rivet", button(R.string.hand_back).text.toString())
            assertTrue("Hand back in the same band", bounds(R.string.hand_back).bottom < px(160))
            assertTrue(button(R.string.stop_work).isShown)
            assertEquals(pass, port.snapshots.size)
            val detached = screen
            detached.detach()
            mount()
            assertTrue(bounds(R.string.hand_back).bottom < px(160))
            assertEquals(pass, port.snapshots.size)
            button(R.string.hand_back).performClick()
            port.snapshots.last().invoke(page)
            assertTrue(displays(R.string.watch))
            assertSame(visit, port.active)
        }
        assertEquals(1, port.requests.size)
        assertEquals(1, port.opened)
    }

    @Test fun stopWinsOverAnOutstandingSnapshotAndLeavesManualHistoryIntact() {
        val page = watch()
        button(R.string.take).performClick()
        port.barriers.single().invoke()
        button(R.string.hand_back).performClick()
        button(R.string.stop_work).performClick()
        port.snapshots.single().invoke(page)
        assertFalse(input.isEnabled)
        port.barriers.last().invoke()
        assertEquals(State.USER, control.state())
        assertTrue(displays(R.string.stopped))
        assertEquals(View.GONE, button(R.string.hand_back).visibility)
        assertTrue(screen.back())
        assertEquals(History.BACK, port.requests.last())
        assertEquals(1, port.opened)
    }

    @Test fun privateTransitionInvalidatesPublicHistoryAndLateHandback() {
        val page = watch()
        session.take()
        port.barriers.single().invoke()
        session.handBack()
        val next = session.transition(port.active!!)!!
        session.settled(next, page.copy(privacy = PageClass.AUTH), site, History.entries.toSet())
        port.snapshots.single().invoke(page)
        port.barriers.last().invoke()
        session.settled(next, page, site, History.entries.toSet())
        assertEquals(State.PRIVATE, control.state())
        assertTrue(displays(R.string.private_page))
        assertNull(session.origin)
        assertFalse(screen.back())
        assertEquals(View.GONE, button(R.string.hand_back).visibility)
        assertEquals(1, port.requests.size)
    }

    @Test fun switchingAndClosingNeverDisplaysAnotherSlotsAddress() {
        input.setText("one.example")
        button(R.string.go).performClick()
        val stale = port.load
        button(R.string.new_tab).performClick()
        assertEquals("", input.text.toString())
        input.setText("two.example")
        button(R.string.go).performClick()
        session.settled(stale, null, null, emptySet())
        assertFalse(displays(R.string.failed))
        button(R.string.new_tab).performClick()
        assertTrue(displays(R.string.full))
        button(R.string.first_tab).performClick()
        assertEquals("", input.text.toString())
        assertTrue(displays(R.string.restore))
        input.setText("draft")
        button(R.string.close_tab).performClick()
        assertEquals("", input.text.toString())
        assertEquals(2, port.requests.size)
    }
}

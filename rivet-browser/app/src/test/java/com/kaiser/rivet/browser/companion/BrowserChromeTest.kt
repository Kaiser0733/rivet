package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserPage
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
    private val site = BrowserAddressPolicy.commit("news.example")!!

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walk())
    }

    private fun button(label: Int) = screen.walk().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }

    private fun displays(label: Int) = screen.walk().filterIsInstance<TextView>()
        .any { it.visibility == View.VISIBLE && it.text.toString() == activity.getString(label) }

    private fun load(url: String = "https://news.example/"): BrowserPage {
        input.setText(url.removePrefix("https://"))
        button(R.string.go).performClick()
        val page = BrowserPage(session.slot, UUID.randomUUID(), 1, UUID.randomUUID(), PageClass.PUBLIC)
        session.settled(port.load, page, BrowserAddressPolicy.web(url), History.entries.toSet())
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

    @Test fun userAndAgentShareTheChromeWithoutModeButtons() {
        val page = load()
        val clickable = screen.walk().filterIsInstance<Button>().map { it.text.toString() }
        assertFalse(clickable.any { it == "Take control" || it == "Hand back" || it == "Hand browser to Rivet" || it == "Stop work" })
        val resources = activity.resources
        assertEquals(0, resources.getIdentifier("take", "string", activity.packageName))
        assertEquals(0, resources.getIdentifier("hand_back", "string", activity.packageName))
        assertEquals(0, resources.getIdentifier("stop_work", "string", activity.packageName))
        assertTrue(input.isEnabled)

        session.agentGo("https://agent.example/")
        assertTrue(input.isEnabled)
        input.setText("user.example")
        button(R.string.go).performClick()
        assertEquals("https://user.example", (port.requests.last() as Navigation.Go).target.address)
        screen.render()
        assertTrue(port.requests.size >= 2)
        assertEquals(page.tab, session.live?.tab)
    }

    @Test fun privateTransitionClearsAddressHistoryAndShowsPrivateNotice() {
        control.attach(UUID.randomUUID())
        val page = load()
        input.setText("accounts.example")
        button(R.string.go).performClick()
        val auth = page.copy(document = UUID.randomUUID(), privacy = PageClass.AUTH)
        session.settled(port.load, auth, BrowserAddressPolicy.web("https://accounts.example/"), History.entries.toSet())
        screen.render()
        assertEquals(State.PRIVATE, control.state())
        assertTrue(displays(R.string.private_page))
        assertNull(session.origin)
        assertFalse(screen.back())
        assertEquals("", input.text.toString())
        assertEquals(2, port.requests.size)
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

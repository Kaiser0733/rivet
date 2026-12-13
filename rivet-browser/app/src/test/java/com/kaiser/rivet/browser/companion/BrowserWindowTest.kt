package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.ComponentCallbacks2
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w360dp-h720dp")
class BrowserWindowTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val fake = InertPort()
    private var stopped = 0
    private val surface = object : BrowserSurface, ManualBrowserPort by fake {
        override fun shutdown() { stopped++ }
    }
    private val state = BrowserProcess.State(activity.applicationContext, BrowserControl(statusOnly = true), surface)
    private val browser = state.browser

    private fun show(): BrowserChrome {
        val screen = state.attach(activity)
        activity.setContentView(screen)
        state.visible(true)
        return screen
    }

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).walk())
    }

    private fun View.input() = walk().filterIsInstance<EditText>().single()
    private fun View.button(label: Int) = walk().filterIsInstance<Button>()
        .single { it.text == activity.getText(label) }

    @Test fun rotationKeepsTheVisitButOldNativeControlsAndImeCannotAct() {
        val first = show()
        first.input().setText("one.example")
        first.button(R.string.go).performClick()
        val visit = fake.active
        assertEquals(View.INVISIBLE, first.viewport.visibility)
        browser.personal(fake.load, BrowserAddressPolicy.commit("final.example"), emptySet())
        assertEquals(View.VISIBLE, first.viewport.visibility)
        state.visible(false)
        state.detach()
        val second = show()
        first.input().setText("stale.example")
        first.input().onEditorAction(EditorInfo.IME_ACTION_GO)
        first.button(R.string.new_tab).performClick()
        assertEquals(1, fake.opened)
        assertEquals(1, fake.requests.size)
        assertSame(visit, fake.active)
        assertEquals("https://final.example", second.input().text.toString())
        second.button(R.string.new_tab).performClick()
        val staleLeave = second.button(R.string.leave)
        second.button(R.string.stay).performClick()
        assertSame(visit, fake.active)
        second.button(R.string.new_tab).performClick()
        staleLeave.performClick()
        assertSame(visit, fake.active)
        second.button(R.string.leave).performClick()
        assertEquals(2, browser.count)
        assertEquals(View.INVISIBLE, second.viewport.visibility)
        assertNull(fake.active)
        assertEquals(1, BrowserProfileStore(activity.noBackupFilesDir).read()!!.selected)
    }

    @Test fun hiddenWindowCanStillShedAPendingRuntimeAndOnlyOnce() {
        val first = show()
        first.input().setText("one.example")
        first.button(R.string.go).performClick()
        state.visible(false)
        state.detach()
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(fake.barriers.isEmpty())
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0, stopped)
        fake.barriers.single().invoke()
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertNull(fake.active)
        assertEquals(1, stopped)
        assertEquals(BrowserControl.Owner.OFF, browser.chrome.owner)
        assertEquals(1, fake.requests.size)
    }
}

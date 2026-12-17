package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.BrowserDocument
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w360dp-h720dp")
class BrowserWindowTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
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

    private fun background() {
        controller.pause().stop()
        state.visible(false)
        val manager = checkNotNull(activity.getSystemService(ActivityManager::class.java))
        shadowOf(manager).setProcesses(listOf(ActivityManager.RunningAppProcessInfo().apply {
            pid = Process.myPid()
            uid = Process.myUid()
            importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        }))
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
        background()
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

    private fun BrowserChrome.loadPage(input: String, final: String) {
        input().setText(input)
        button(R.string.go).performClick()
        BrowserDocument(browser, checkNotNull(fake.active)).apply {
            begin(fake.load)
            start()
            assertTrue(location(final))
            stop(true)
        }
        assertEquals(final, input().text.toString())
        assertEquals(View.VISIBLE, viewport.visibility)
    }

    @Test fun switchingAndClosingOfferTheSameHomeWithoutReplayingThePage() {
        val screen = show()
        screen.loadPage("one.example", "https://one.example/guide")
        screen.button(R.string.new_tab).performClick()
        screen.button(R.string.leave).performClick()
        screen.loadPage("two.example", "https://two.example/")
        screen.button(R.string.new_tab).performClick()
        assertEquals(2, browser.count)
        screen.button(R.string.first_tab).performClick()
        screen.button(R.string.leave).performClick()
        assertEquals("https://one.example", screen.input().text.toString())
        assertEquals(View.INVISIBLE, screen.viewport.visibility)
        assertNull(fake.active)
        screen.button(R.string.second_tab).performClick()
        assertEquals("https://two.example", screen.input().text.toString())
        screen.button(R.string.close_tab).performClick()
        assertEquals("https://one.example", screen.input().text.toString())
        assertEquals(2, fake.requests.size)
        screen.button(R.string.go).performClick()
        assertEquals(3, fake.requests.size)
        assertEquals("https://one.example", (fake.requests.last() as Navigation.Go).target.address)
    }

    @Test fun homeThenReturnKeepsTheLivePageThroughARoutineBackgroundTrim() {
        val screen = show()
        screen.loadPage("one.example", "https://one.example/")
        val visit = fake.active
        state.visible(false)
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        fake.barriers.toList().forEach { it() }
        state.visible(true)
        assertSame(visit, fake.active)
        assertEquals("https://one.example/", screen.input().text.toString())
        assertEquals(View.VISIBLE, screen.viewport.visibility)
        assertEquals(0, stopped)
        assertEquals(1, fake.requests.size)
    }

    @Test fun severePressureStillReleasesThePageAndColdRestoreIsLayoutOnly() {
        val screen = show()
        screen.loadPage("one.example", "https://one.example/")
        background()
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        fake.barriers.single().invoke()
        assertNull(fake.active)
        assertEquals(1, stopped)
        val cold = BrowserProcess.State(activity.applicationContext, BrowserControl(statusOnly = true), surface)
        assertEquals("", cold.attach(activity).input().text.toString())
        assertEquals(1, fake.requests.size)
    }

    @Test fun lateKeyboardEditFromAnotherTabCannotClearTheParkedHome() {
        val screen = show()
        screen.loadPage("one.example", "https://one.example/")
        screen.button(R.string.new_tab).performClick()
        screen.button(R.string.leave).performClick()
        screen.loadPage("two.example", "https://two.example/")
        val old = screen.input()
        old.requestFocus()
        val keyboard = checkNotNull(old.onCreateInputConnection(EditorInfo()))
        screen.button(R.string.first_tab).performClick()
        screen.button(R.string.leave).performClick()
        assertEquals("https://one.example", screen.input().text.toString())
        keyboard.deleteSurroundingText(100, 100)
        assertEquals("https://one.example", screen.input().text.toString())
        assertEquals(2, fake.requests.size)
    }
}

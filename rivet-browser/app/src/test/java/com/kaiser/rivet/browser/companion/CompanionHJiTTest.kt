package com.kaiser.rivet.browser.companion

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.AdaptiveIconDrawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.BrowserDocument
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation
import com.kaiser.rivet.browser.ipc.BrowserWire
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w384dp-h853dp")
class CompanionHJiTTest {
    private val app = RuntimeEnvironment.getApplication()
    private val requests = mutableListOf<Navigation>()
    private var shutdowns = 0

    private inner class Launch {
        val port = InertPort()
        val control = BrowserControl(statusOnly = true)
        val state = BrowserProcess.State(app, control, object : BrowserSurface, ManualBrowserPort by port {
            override fun shutdown() { shutdowns++ }
        })
        val browser get() = state.browser
        val chrome get() = checkNotNull(state.chrome)
        val activity get() = chrome.context as BrowserActivity
        val secure get() = activity.window.attributes.flags and FLAG_SECURE != 0
        val input get() = chrome.walk().filterIsInstance<EditText>().single()
        fun button(label: Int) = chrome.walk().filterIsInstance<Button>().single { it.text == app.getString(label) }
        fun shown(text: String) = chrome.walk().filterIsInstance<TextView>().singleOrNull {
            it.text.toString() == text && it.isShown
        }
        fun openMenu() {
            val more = chrome.walk().singleOrNull { it.contentDescription == "More" && it.isShown }
            assertNotNull("More must remain visible", more)
            more!!.performClick()
        }
        fun send(text: String, ime: Boolean = false) {
            input.requestFocus()
            input.setText(text)
            if (ime) input.onEditorAction(EditorInfo.IME_ACTION_GO)
            else button(R.string.go).performClick()
        }
        fun settle(url: String) {
            BrowserDocument(browser, checkNotNull(port.active)).apply {
                begin(port.load)
                start()
                assertTrue(location(url))
                stop(true)
            }
        }
        fun drain() = port.barriers.toList().forEach { it() }
        fun memory(low: Boolean) {
            shadowOf(app.getSystemService(ActivityManager::class.java)!!).setMemoryInfo(
                ActivityManager.MemoryInfo().apply {
                    lowMemory = low
                    threshold = 128_000_000L
                    availMem = if (low) 64_000_000L else 800_000_000L
                }
            )
            state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
    }

    private fun launch(check: Launch.() -> Unit) {
        val field = BrowserProcess::class.java.getDeclaredField("state").apply { isAccessible = true }
        val previous = field.get(BrowserProcess)
        val entry = Launch()
        field.set(BrowserProcess, entry.state)
        try {
            val intent = Intent.makeMainActivity(ComponentName(app, BrowserActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = Robolectric.buildActivity(BrowserActivity::class.java, intent).setup()
            try {
                entry.check()
                requests += entry.port.requests
                assertEquals(BrowserWire.State.DETACHED, entry.control.state())
                assertFalse(activity.get().isFinishing)
            } finally {
                activity.pause().stop().destroy()
            }
        } finally {
            field.set(BrowserProcess, previous)
        }
    }

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).walk())
    }

    @Test fun manualHomeCaptureNeverExtendsToNavigationOrUnknownContent() = launch {
        assertFalse("local home", secure)
        input.setText("https://secret.example/token")
        assertTrue(secure)
        send("example.com")
        assertTrue(secure)
        settle("https://example.com/")
        assertFalse("settled public page", secure)
        state.visible(false)
        assertTrue(secure)
        state.visible(true)
        assertFalse(secure)
        for (url in listOf("https://accounts.google.com/", "https://example.com/?code=x",
                "https://unknown.example/", "https://example.com/login", "https://example.com/#token")) {
            send(url)
            settle(url)
            assertTrue(url, secure)
        }
    }

    @Test fun visibleLowMemoryNeverFinishesTheLauncherAndSecondGoIsExplicit() = launch {
        send("example.com")
        val stale = port.load
        memory(low = true)
        drain()
        assertEquals("visible Go must not kill the app", 0, shutdowns)
        assertNull(port.active)
        assertEquals(ManualBrowser.Notice.PRESSURE, browser.notice)
        assertNotNull(shown(app.getString(R.string.pressure)))
        browser.personal(stale, BrowserAddressPolicy.web("https://example.com/"), emptySet())
        assertNull(browser.address)
        assertEquals(1, port.requests.size)
        send("example.org", ime = true)
        settle("https://example.org/")
        assertEquals(2, port.requests.size)
        assertEquals(0, shutdowns)
    }

    @Test fun staleTrimAfterLoadOrWhileTypingCannotTurnOffTheVisibleShell() = launch {
        memory(low = false)
        drain()
        assertEquals(0, shutdowns)
        send("example.org")
        settle("https://example.org/")
        memory(low = false)
        drain()
        assertEquals(0, shutdowns)
        assertEquals("https://example.org/", browser.address)
        @Suppress("DEPRECATION")
        state.onLowMemory()
        drain()
        assertEquals(0, shutdowns)
        assertNull(port.active)
    }

    @Test fun confirmedTurnOffReopensOnUsefulLocalHomeNeverReplayingLogin() {
        launch {
            send("account.example")
            settle("https://account.example/callback?code=private")
            if (!button(R.string.turn_off).isShown) openMenu()
            button(R.string.turn_off).performClick()
            assertNotNull(shown(app.getString(R.string.leave)))
            button(R.string.leave).performClick()
            drain()
            assertEquals(1, shutdowns)
        }
        launch {
            assertNull(shown("Tab content unavailable. Enter an address to continue."))
            assertEquals("", input.text.toString())
            assertTrue(port.requests.isEmpty())
            assertEquals(1, requests.size)
            val google = shown("Google")
            assertNotNull("one-tap Google", google)
            google!!.performClick()
            assertEquals("https://www.google.com/", (port.requests.single() as Navigation.Go).target.address)
            assertNull(shown("Google"))
        }
    }

    @Test fun chromeOffersOneAddressAndKeepsSecondaryActionsOutOfTheWay() = launch {
        assertNotNull(shown("New tab"))
        assertTrue(input.isShown)
        assertTrue(button(R.string.go).isShown)
        assertFalse(button(R.string.turn_off).isShown)
        assertFalse(button(R.string.first_tab).isShown)
        openMenu()
        assertTrue(button(R.string.turn_off).isShown)
        assertTrue(button(R.string.first_tab).isShown)
        assertTrue(chrome.back())
        assertFalse(button(R.string.first_tab).isShown)
        assertTrue(port.requests.isEmpty())
        assertEquals("Take over", app.getString(R.string.take))
        assertEquals("Hand back", app.getString(R.string.hand_back))
    }

    @Test fun adaptiveBrowserIconResolvesAtLauncherSize() {
        val id = app.resources.getIdentifier("browser_launcher", "mipmap", app.packageName)
        assertTrue("adaptive browser icon missing", id != 0)
        val icon = app.getDrawable(id)
        assertTrue(icon is AdaptiveIconDrawable)
        assertTrue(icon!!.intrinsicWidth >= 48)
    }
}

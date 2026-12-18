package com.kaiser.rivet.browser.companion

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.InertPort
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation
import com.kaiser.rivet.browser.companion.engine.TabVisit
import com.kaiser.rivet.browser.ipc.BrowserWire
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w360dp-h720dp")
class BrowserLauncherJiTTest {
    private val app = RuntimeEnvironment.getApplication()
    private val control = BrowserControl(statusOnly = true)
    private val port = InertPort()
    private var abortOpen = false
    private var alive = true
    private var shutdowns = 0
    private val surface = object : BrowserSurface, ManualBrowserPort by port {
        override val available get() = alive
        override val resident get() = !alive || port.active != null
        override fun openBlank(visit: TabVisit): Boolean {
            if (!abortOpen) return port.openBlank(visit)
            alive = false
            return false
        }
        override fun shutdown() { shutdowns++ }
    }
    private val state = BrowserProcess.State(app, control, surface)
    private val browser get() = state.browser

    private fun launch(check: BrowserChrome.(ActivityController<BrowserActivity>) -> Unit) {
        val field = BrowserProcess::class.java.getDeclaredField("state").apply { isAccessible = true }
        val previous = field.get(BrowserProcess)
        val intent = Intent.makeMainActivity(ComponentName(app, BrowserActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        field.set(BrowserProcess, state)
        try {
            val activity = Robolectric.buildActivity(BrowserActivity::class.java, intent).setup()
            try {
                checkNotNull(state.chrome).check(activity)
                assertFalse(activity.get().isFinishing)
                assertEquals(BrowserWire.State.DETACHED, control.state())
            } finally {
                activity.pause().stop().destroy()
            }
        } finally {
            field.set(BrowserProcess, previous)
        }
    }

    private fun View.views(): Sequence<View> = sequence {
        yield(this@views)
        if (this@views is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).views())
    }

    private fun BrowserChrome.button(label: Int) =
        views().filterIsInstance<Button>().single { it.text == app.getText(label) }

    private fun BrowserChrome.go(ime: Boolean = false) {
        val input = views().filterIsInstance<EditText>().single()
        input.requestFocus()
        input.setText("https://first.example/")
        if (ime) input.onEditorAction(EditorInfo.IME_ACTION_GO)
        else assertTrue(button(R.string.go).performClick())
    }

    private fun BrowserChrome.finishPage() {
        port.barriers.toList().forEach { it() }
        assertEquals(0, shutdowns)
        browser.personal(port.load, BrowserAddressPolicy.commit("https://first.example/"), emptySet())
        assertEquals(View.VISIBLE, viewport.visibility)
        assertEquals(1, port.requests.size)
        assertEquals(1, port.opened)
        assertTrue(browser.manual)
    }

    private fun BrowserChrome.closeFailedEngine() {
        assertFalse(browser.manual)
        assertFalse(button(R.string.go).isEnabled)
        assertEquals(View.INVISIBLE, viewport.visibility)
        assertEquals(0, shutdowns)
        assertTrue(button(R.string.turn_off).isEnabled)
        button(R.string.turn_off).performClick()
        port.barriers.single().invoke()
        assertEquals(1, shutdowns)
    }

    @Test fun directLauncherNeedsNoRivetSelectionOrHandshake() = launch {
        go()
        finishPage()
    }

    @Test fun viewIntentOpensTheHttpsLinkInThePersonalCompanion() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/login"))
            .setClass(app, BrowserActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val field = BrowserProcess::class.java.getDeclaredField("state").apply { isAccessible = true }
        val previous = field.get(BrowserProcess)
        field.set(BrowserProcess, state)
        try {
            val activity = Robolectric.buildActivity(BrowserActivity::class.java, intent).setup()
            try {
                val request = port.requests.single() as Navigation.Go
                assertEquals("https://example.org/login", request.target.address)
                assertFalse(activity.get().isFinishing)
            } finally {
                activity.pause().stop().destroy()
            }
        } finally {
            field.set(BrowserProcess, previous)
        }
    }

    @Test fun launcherFirstGoSurvivesQueuedPressureWhenUserReturns() = launch { activity ->
        go()
        activity.pause().stop()
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        val queued = port.barriers.single()
        activity.restart().start().resume()
        queued.invoke()
        assertFalse(activity.get().isFinishing)
        finishPage()
    }

    @Test fun userReturningBeforeTheExpiredIdleCallbackIsNotSentBackToRivet() = launch {
        go()
        finishPage()
        state.visible(false)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        state.visible(true)
        port.barriers.toList().forEach { it() }
        assertEquals(0, shutdowns)
        assertTrue(browser.manual)
        assertEquals("https://first.example/", browser.address)
        assertEquals(1, port.requests.size)
    }

    @Test fun userReturningDuringIdleDrainKeepsTheTabWithoutReplayingGo() = launch {
        go(ime = true)
        finishPage()
        state.visible(false)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        browser.checkIdle()
        assertFalse(browser.manual)
        assertEquals(1, port.barriers.size)
        state.visible(true)
        port.barriers.toList().forEach { it() }
        assertEquals(0, shutdowns)
        assertTrue(browser.manual)
        assertEquals("https://first.example/", browser.address)
        assertEquals(1, port.requests.size)
    }

    @Test fun moreIsCompactAndPersonalOwnershipStaysOnTheHomeSurface() = launch {
        val more = views().single { it.contentDescription == app.getText(R.string.more) }
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        fun layout() {
            fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(px(n), View.MeasureSpec.EXACTLY)
            measure(exact(360), exact(720))
            layout(0, 0, px(360), px(720))
        }
        fun shown(text: String) = views().filterIsInstance<TextView>().any { it.isShown && it.text == text }
        assertTrue(shown("New tab · Agent access is off"))
        assertFalse(button(R.string.turn_off).isShown)
        assertFalse(button(R.string.take).isShown)
        assertFalse(button(R.string.hand_back).isShown)

        repeat(2) {
            more.performClick()
            layout()
            val card = button(R.string.turn_off)
            assertTrue(card.isShown)
            val bounds = Rect(0, 0, card.width, card.height)
            offsetDescendantRectToMyCoords(card, bounds)
            val anchor = Rect(0, 0, more.width, more.height)
            offsetDescendantRectToMyCoords(more, anchor)
            assertTrue("menu ends near toolbar: $bounds, anchor: $anchor", bounds.bottom - anchor.bottom < px(200))
            assertTrue("menu has side margins and doesn't replace the page", card.width < px(274))
            assertNotNull(button(R.string.new_tab).compoundDrawables[1])
            assertFalse(button(R.string.first_tab).isShown)
            assertFalse(button(R.string.reload).isShown)
            assertTrue(shown("Google"))
            val editor = views().filterIsInstance<EditText>().single()
            editor.setText("queued.example")
            editor.onEditorAction(EditorInfo.IME_ACTION_GO)
            editor.text.clear()
            assertTrue(port.requests.isEmpty())
            val overlay = views().single { it.contentDescription == "Dismiss menu" }
            assertTrue(overlay.isShown)
            overlay.performClick()
            assertFalse(card.isShown)
            assertTrue(port.requests.isEmpty())
        }

        more.performClick()
        button(R.string.new_tab).performClick()
        more.performClick()
        assertTrue(button(R.string.first_tab).isShown)
        assertTrue(button(R.string.second_tab).isShown)
        assertTrue(back())
        assertFalse(button(R.string.turn_off).isShown)
        assertEquals(BrowserWire.State.DETACHED, control.state())
        assertTrue(port.requests.isEmpty())
        assertTrue(port.snapshots.isEmpty())
    }

    @Test fun settingsStatusProbeDoesNotGrantAgentAccessOrChangeImeGo() {
        val id = UUID.randomUUID()
        assertTrue(control.attach(id))
        assertEquals(BrowserWire.State.PRIVATE, control.state())
        assertNull(control.disconnect(id))
        launch {
            go(ime = true)
            finishPage()
        }
    }

    @Test fun coldEngineOpenFailureStillOffersAnExitWithoutRetry() = launch {
        abortOpen = true
        go()
        assertTrue(port.requests.isEmpty())
        closeFailedEngine()
    }

    @Test fun runtimeLossDuringGoDoesNotLeaveADeadWindowOrRetry() = launch {
        go()
        alive = false
        browser.rendererLost(checkNotNull(port.active))
        browser.personal(port.load, BrowserAddressPolicy.commit("late.example"), emptySet())
        assertTrue(views().filterIsInstance<TextView>().any { it.text.contains("reopen") })
        assertEquals(1, port.requests.size)
        assertEquals(1, port.released)
        closeFailedEngine()
    }

    private fun memory(low: Boolean) {
        val manager = checkNotNull(app.getSystemService(ActivityManager::class.java))
        shadowOf(manager).setMemoryInfo(ActivityManager.MemoryInfo().apply {
            lowMemory = low
            threshold = 100_000_000L
            availMem = if (low) 50_000_000L else 800_000_000L
            totalMem = 2_000_000_000L
        })
        state.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }

    private fun importance(value: Int) {
        val manager = checkNotNull(app.getSystemService(ActivityManager::class.java))
        shadowOf(manager).setProcesses(listOf(ActivityManager.RunningAppProcessInfo().apply {
            pid = Process.myPid()
            uid = Process.myUid()
            importance = value
        }))
    }

    @Config(sdk = [28, 33, 35])
    @Test fun launcherGoStillWorksWhenAndroidBringsTheTaskForwardBeforeOnStart() = launch { activity ->
        go()
        finishPage()
        activity.pause().stop()
        importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        memory(low = true)
        val queued = port.barriers.single()

        importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        queued.invoke()
        activity.restart().start().resume()

        assertEquals("A queued pressure shutdown must not close the returning launcher", 0, shutdowns)
        assertEquals("https://first.example/", browser.address)
        val input = views().filterIsInstance<EditText>().single()
        input.requestFocus()
        input.setText("example.com")
        button(R.string.go).performClick()
        assertEquals(2, port.requests.size)
        assertEquals("https://example.com", (port.requests.last() as Navigation.Go).target.address)
        assertEquals(1, port.opened)
    }

    @Test fun personalBrowserSaysAgentAccessIsOffEvenAfterGoAndReopen() = launch { activity ->
        go()
        finishPage()
        fun check() {
            assertTrue(views().filterIsInstance<TextView>().any { it.isShown && it.text == "Agent access is off" })
            assertFalse(button(R.string.take).isShown)
            assertFalse(button(R.string.hand_back).isShown)
        }
        check()
        views().single { it.contentDescription == app.getText(R.string.more) }.performClick()
        check()
        activity.pause().stop().restart().start().resume()
        check()
        assertEquals(1, port.requests.size)
    }

    @Test fun stalePressureDuringVisibleFirstGoDoesNotKillAHealthyLaunch() = launch {
        go()
        memory(low = false)
        finishPage()
    }

    @Test fun hiddenLoadingWindowCannotClaimTheForegroundException() = launch { activity ->
        go()
        activity.pause().stop()
        importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        memory(low = false)
        port.barriers.single().invoke()
        assertEquals(1, shutdowns)
        assertNull(port.active)
        activity.restart().start().resume()
    }

    @Test fun actualBackgroundLowMemoryStillShutsTheEngineDownOnce() = launch { activity ->
        go()
        activity.pause().stop()
        importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        memory(low = true)
        port.barriers.single().invoke()
        assertEquals(1, shutdowns)
        assertNull(port.active)
        assertEquals(1, port.requests.size)
        activity.restart().start().resume()
    }

    @Test fun settledManualPagesAllowCaptureButAccountTransitionsStayGuarded() = launch {
        fun guarded() = (context as BrowserActivity).window.attributes.flags and
            android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        for ((url, capture) in listOf(
            "https://docs.python.org/3/library/json.html" to true,
            "https://www.rfc-editor.org/rfc/rfc9110.html" to true,
            "https://example.com.evil.example/" to false,
            "https://example.org:8443/" to false,
            "https://docs.python.org/3/library/json.html?account=1" to false,
            "https://www.google.com/" to true,
            "https://accounts.google.com/signin" to false
        )) {
            browser.go(url)
            assertTrue(guarded())
            browser.personal(port.load, BrowserAddressPolicy.web(url), emptySet())
            assertEquals(url, !capture, guarded())
            permissions.addView(TextView(context))
            assertTrue(guarded())
            permissions.removeAllViews()
            assertEquals(url, !capture, guarded())
            resumed(false)
            assertTrue(guarded())
            resumed(true)
        }
    }
}

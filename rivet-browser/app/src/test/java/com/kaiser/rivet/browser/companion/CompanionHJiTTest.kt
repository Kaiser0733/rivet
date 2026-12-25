package com.kaiser.rivet.browser.companion

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Intent
import android.graphics.Insets
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.view.WindowInsets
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
import org.robolectric.android.controller.ActivityController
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
        lateinit var controller: ActivityController<BrowserActivity>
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
                entry.controller = activity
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
        assertNotNull(shown("New tab · Agent access is off"))
        assertTrue(input.isShown)
        assertFalse(button(R.string.go).isShown)
        assertFalse(button(R.string.turn_off).isShown)
        assertFalse(button(R.string.first_tab).isShown)
        openMenu()
        assertTrue(button(R.string.turn_off).isShown)
        assertFalse(button(R.string.first_tab).isShown)
        assertTrue(chrome.back())
        assertFalse(button(R.string.first_tab).isShown)
        assertTrue(port.requests.isEmpty())
        assertEquals("Take control", app.getString(R.string.take))
        assertEquals("Hand browser to Rivet", app.getString(R.string.hand_back))
    }

    @Test fun adaptiveBrowserIconResolvesAtLauncherSize() {
        val id = app.resources.getIdentifier("browser_launcher", "mipmap", app.packageName)
        assertTrue("adaptive browser icon missing", id != 0)
        val icon = app.getDrawable(id)
        assertTrue(icon is AdaptiveIconDrawable)
        assertTrue(icon!!.intrinsicWidth >= 48)
    }

    @Test fun coldLauncherCentersOneSearchAndOpensOnlyTheChosenShortcut() = launch {
        val width = (360 * chrome.resources.displayMetrics.density).toInt()
        val height = (720 * chrome.resources.displayMetrics.density).toInt()
        fun exact(raw: Int) = View.MeasureSpec.makeMeasureSpec(raw, View.MeasureSpec.EXACTLY)
        chrome.measure(exact(width), exact(height))
        chrome.layout(0, 0, width, height)
        fun editorTop(): Int {
            chrome.measure(exact(width), exact(height))
            chrome.layout(0, 0, width, height)
            val bounds = Rect(0, 0, input.width, input.height)
            chrome.offsetDescendantRectToMyCoords(input, bounds)
            return bounds.top
        }
        val homeTop = editorTop()
        assertTrue("home address below the portrait, not in the top toolbar", homeTop > height / 5)
        assertFalse("no Go until text is entered", button(R.string.go).isShown)
        assertFalse(secure)
        val editor = input
        input.requestFocus()
        input.setText("rivet android")
        assertTrue(secure)
        assertTrue(button(R.string.go).isShown)
        input.text.clear()
        chrome.requestFocus()
        assertFalse(secure)
        assertTrue(port.requests.isEmpty())
        shown("Wikipedia")!!.performClick()
        assertEquals("https://www.wikipedia.org/", (port.requests.single() as Navigation.Go).target.address)
        assertTrue(secure)
        settle("https://www.wikipedia.org/")
        assertFalse(secure)
        assertNull(shown("Wikipedia"))
        assertSame(editor, input)
        val pageTop = editorTop()
        assertTrue("the same address becomes the reading toolbar", pageTop < homeTop && pageTop < height / 3)
    }

    @Test fun phoneScreenshotAfterGoogleAndKaggleDoesNotGrantAgentAccess() = launch {
        assertFalse(secure)
        shown("Google")!!.performClick()
        assertTrue(secure)
        settle("https://www.google.com/")
        assertFalse("Google home", secure)
        for (url in listOf(
            "https://www.google.com/search?q=coffee+beans",
            "https://www.kaggle.com/code/user/model/logs?scriptVersionId=592",
            "https://developer.android.com/reference/android/view/View"
        )) {
            send(url, ime = true)
            assertTrue(secure)
            settle(url)
            assertFalse(url, secure)
            assertFalse(button(R.string.hand_back).isShown)
            assertFalse(button(R.string.take).isShown)
            assertEquals(BrowserWire.State.DETACHED, control.state())
            assertTrue(port.snapshots.isEmpty())
        }
        assertEquals(4, port.requests.size)
    }

    @Test fun privateRedirectAndSystemPanelsReguardBeforeReturnToTheSamePage() = launch {
        val url = "https://www.kaggle.com/datasets"
        send(url)
        settle(url)
        assertFalse(secure)
        browser.blocked(checkNotNull(port.active), ManualBrowser.Notice.DENIED)
        assertFalse("a permission refusal did not replace the page", secure)
        browser.blocked(checkNotNull(port.active), ManualBrowser.Notice.POPUP)
        assertFalse("a rejected popup did not replace the page", secure)
        chrome.transfers.addView(TextView(activity))
        assertTrue(secure)
        chrome.transfers.removeAllViews()
        assertFalse(secure)
        chrome.permissions.addView(TextView(activity))
        assertTrue(secure)
        chrome.permissions.removeAllViews()
        assertFalse(secure)
        input.requestFocus()
        assertTrue(secure)
        for (secret in listOf(
            "https://accounts.google.com/v3/signin/identifier",
            "https://www.kaggle.com/account/login",
            "https://www.kaggle.com/oauth/callback?code=private",
            "https://www.kaggle.com/%6Cogin",
            "https://www.kaggle.com/#access_token=private",
            "https://www.kaggle.com/?token=private",
            "https://www.kaggle.com/%256Cogin",
            "https://www.kaggle.com/?samlresponse=private"
        )) {
            send(url)
            settle(secret)
            assertTrue(secret, secure)
        }
        send(url)
        settle(url)
        controller.pause().stop()
        assertTrue(secure)
        controller.restart().start().resume()
        assertFalse(secure)
        controller.recreate()
        assertFalse(secure)
        assertEquals(url, input.text.toString())
        assertEquals(10, port.requests.size)
    }

    @Config(sdk = [35])
    @Test fun currentAndroidProtectsScreenSharingAndThePageKeyboardSeparately() = launch {
        assertFalse(secure)
        assertEquals(View.CONTENT_SENSITIVITY_SENSITIVE, chrome.contentSensitivity)
        send("kaggle.com")
        settle("https://www.kaggle.com/")
        assertFalse(secure)
        fun ime(visible: Boolean) {
            chrome.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (visible) 400 else 0))
                .setVisible(WindowInsets.Type.ime(), visible)
                .build())
        }
        ime(true)
        assertTrue(secure)
        ime(false)
        assertFalse(secure)
    }

    @Config(sdk = [35], qualifiers = "w360dp-h800dp-night-xhdpi")
    @Test fun largeTypeShortWindowStillLeavesAnEditableAddressAndNamedActions() {
        RuntimeEnvironment.setFontScale(1.5f)
        launch {
            val scale = chrome.resources.displayMetrics.density
            val span = (360 * scale).toInt()
            val exact = View.MeasureSpec.makeMeasureSpec(span, View.MeasureSpec.EXACTLY)
            input.requestFocus()
            input.setText("https://www.kaggle.com/code/user/experiment-1")
            chrome.measure(exact, exact)
            chrome.layout(0, 0, span, span)
            assertTrue(input.width >= 190 * scale)
            val go = button(R.string.go)
            assertTrue(go.isShown && go.width >= 48 * scale && go.height >= 48 * scale)
            assertTrue(secure)
            for (name in listOf("Close browser", "More")) {
                val action = chrome.walk().singleOrNull { it.contentDescription == name && it.isShown }
                assertNotNull(name, action)
                assertTrue(action!!.width >= 48 * scale && action.height >= 48 * scale)
            }
            go.performClick()
            settle("https://www.kaggle.com/code/user/experiment-1")
            assertFalse(secure)
            assertEquals(1, port.requests.size)
        }
    }

    @Test fun phoneChromeKeepsControlsCompactAndShowsOneSiteWhileReading() = launch {
        val close = chrome.walk().singleOrNull { it.contentDescription == "Close browser" }
        assertNotNull("close without discarding the tab", close)
        assertTrue(close!!.isShown)
        assertNotNull(shown("New tab · Agent access is off"))
        assertNotNull(shown("Google"))
        assertTrue(input.isShown)
        send("kaggle.com")
        settle("https://www.kaggle.com/")
        assertNull(shown("Only you can see this page"))
        assertFalse(button(R.string.go).isShown)
        assertNotNull(chrome.walk().singleOrNull { it.contentDescription == "Reload" && it.isShown })
        assertTrue(input.requestFocus())
        assertTrue(button(R.string.go).isShown)
        assertEquals(1, port.requests.size)
        assertFalse(button(R.string.turn_off).isShown)
    }
}

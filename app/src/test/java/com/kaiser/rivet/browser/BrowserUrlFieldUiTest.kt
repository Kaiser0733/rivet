package com.kaiser.rivet.browser

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.webkit.WebView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import com.kaiser.rivet.ui.browser.BrowserScreen
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowWebView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserUrlFieldUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aBlankTabOffersSearchAndItsErrorCanBeDismissed() {
        val session = sessionAt("")
        session.showError(BrowserFailure("browser_load_failed", "The page could not load."))
        show(session)
        compose.onNodeWithText("DuckDuckGo").assertExists()
        compose.onNodeWithText("Dismiss").performClick()
        compose.onNodeWithText("The page could not load.").assertDoesNotExist()
        assertTrue(session.state.value.visible)
    }

    @Test fun duckDuckGoLoadsFromTheStartPage() {
        lateinit var root: View
        val session = sessionAt("", rendererVisible = true)
        compose.setContent {
            root = LocalView.current
            BrowserScreen(session = session, onClose = {})
        }

        compose.onNodeWithText("DuckDuckGo").performClick()

        assertWebViewLoads(root, session, BrowserUrlPolicy.DUCKDUCKGO_HOME)
    }

    @Test fun nativeNewTabHasOneCenteredAddressAndRealShortcuts() {
        lateinit var root: View
        val session = sessionAt("", rendererVisible = true)
        compose.setContent {
            root = LocalView.current
            BrowserScreen(session = session, onClose = {})
        }
        compose.onNodeWithText("Address or search").assertIsDisplayed()
        val editor = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue("the search address is in the body", editor.top.value >= 140f)
        assertEquals("", session.state.value.url)
        val activity = generateSequence(root.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().first()
        assertEquals(0, activity.window.attributes.flags and FLAG_SECURE)
        compose.onNodeWithText("Wikipedia").performClick()
        assertWebViewLoads(root, session, "https://www.wikipedia.org/")
        assertEquals(0, activity.window.attributes.flags and FLAG_SECURE)
    }

    @Test fun searchLoadsInTheNextSessionWhenTheScreenStaysMounted() {
        lateinit var root: View
        val current = mutableStateOf(sessionAt("", rendererVisible = true))
        val next = sessionAt("", rendererVisible = true)
        compose.setContent {
            root = LocalView.current
            BrowserScreen(session = current.value, onClose = {})
        }
        compose.runOnIdle { checkNotNull(findWebView(root)) }

        compose.runOnIdle { current.value = next }
        tapUrl()
        compose.onNode(hasSetTextAction()).performTextInput("rivet browser")
        compose.onNode(hasSetTextAction()).performImeAction()

        assertWebViewLoads(root, next, "https://html.duckduckgo.com/html/?q=rivet+browser")
    }

    @Test fun theAddressBarLoadsASiteSearchAfterSubmit() {
        lateinit var root: View
        val session = sessionAt("", rendererVisible = true)
        compose.setContent {
            root = LocalView.current
            BrowserScreen(session = session, onClose = {})
        }
        tapUrl()
        compose.onNode(hasSetTextAction()).performTextInput("site:kaggle.com chess openings")
        compose.onNode(hasSetTextAction()).performImeAction()

        assertWebViewLoads(root, session, "https://html.duckduckgo.com/html/?q=site%3Akaggle.com+chess+openings")
    }

    private fun assertWebViewLoads(root: View, session: BrowserSession, url: String) {
        fun loadedUrl() = findWebView(root)?.let { shadowOf(it).lastLoadedUrl }
        compose.waitForIdle()
        try {
            compose.waitUntil(timeoutMillis = 3_000) {
                shadowOf(Looper.getMainLooper()).idle()
                loadedUrl() == url
            }
        } catch (timeout: ComposeTimeoutException) {
            val state = session.state.value
            throw AssertionError("Expected WebView to load $url, saw ${loadedUrl()}. " +
                "Session URL: ${state.url}, renderer requested: ${state.rendererVisible}, error: ${state.error}", timeout)
        }
    }

    @Test fun systemBackAtTheStartPageClosesTheBrowserThroughItsCaller() {
        val dispatcher = AtomicReference<OnBackPressedDispatcher>()
        val session = sessionAt("")
        var closed = false
        compose.setContent {
            dispatcher.set(LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher)
            BrowserScreen(session, onClose = { closed = true })
        }
        compose.runOnIdle { requireNotNull(dispatcher.get()).onBackPressed() }
        compose.runOnIdle { assertTrue(closed) }
    }

    private fun sessionAt(url: String, rendererVisible: Boolean = false): BrowserSession {
        val app: Application = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(
            ActivityManager.MemoryInfo().apply {
                availMem = 2L * 1024 * 1024 * 1024
                totalMem = 2 * availMem
            },
        )
        val session = BrowserSession(app, models = null)
        val field = BrowserSession::class.java.getDeclaredField("_state")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val state = field.get(session) as MutableStateFlow<BrowserUiState>
        state.value = state.value.copy(
            visible = true,
            url = url,
            pageReady = true,
            rendererVisible = rendererVisible,
            activeWindowId = "test-window",
        )
        return session
    }

    private fun show(session: BrowserSession) {
        compose.setContent {
            BrowserScreen(session = session, onClose = {})
        }
        compose.waitForIdle()
    }

    private fun selection(): TextRange =
        compose.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.TextSelectionRange]

    private fun editableText(): String =
        compose.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text

    private fun tapUrl() {
        compose.onNode(hasSetTextAction()).performTouchInput { click() }
        compose.waitForIdle()
    }

    @Config(shadows = [WebViewWithNativeFocus::class])
    @Test fun pageTouchKeepsNativeEditorFocusAfterAddressEditing() {
        val url = "https://example.com/help"
        val session = sessionAt(url, rendererVisible = true)
        lateinit var root: View
        compose.setContent {
            root = LocalView.current
            BrowserScreen(session = session, onClose = {})
        }
        tapUrl()
        assertEquals(TextRange(0, url.length), selection())
        assertTrue(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.Focused])

        compose.runOnIdle {
            val web = checkNotNull(findWebView(root))
            assertTrue(web.width > 0)
            web.requestFocus()
            touchPage(web)
            assertTrue("the WebView lost native focus during the page touch", web.isFocused)
        }

        assertFalse(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.Focused])
        tapUrl()
        assertEquals(TextRange(0, url.length), selection())
    }

    private fun touchPage(web: WebView) {
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 5f, 5f, 0)
        try {
            web.dispatchTouchEvent(down)
        } finally {
            down.recycle()
        }
    }

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) {
            findWebView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    @Test fun unfocusedMidStringTapSelectsTheWholeUrlAndTypingReplacesIt() {
        val url = "https://example.org/"
        val session = sessionAt(url)
        show(session)

        tapUrl()
        assertEquals(TextRange(0, url.length), selection())

        compose.onNode(hasSetTextAction()).performTextInput("abc")
        compose.waitForIdle()
        assertEquals("abc", editableText())
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Config(shadows = [WebViewWithNativeFocus::class])
    @Test fun pageTouchTakesFocusFromTheAddressFieldWithoutHidingTheKeyboard() {
        val session = sessionAt("https://example.org/", rendererVisible = true)
        val keyboard = RecordingKeyboardController()
        lateinit var root: View
        compose.setContent {
            root = LocalView.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                BrowserScreen(session = session, onClose = {})
            }
        }
        tapUrl()

        compose.runOnIdle {
            val web = checkNotNull(findWebView(root))
            assertFalse(web.hasFocus())
            touchPage(web)
            assertTrue("the page touch did not focus the WebView", web.isFocused)
        }
        assertFalse("page interaction must not dismiss the WebView IME", keyboard.hidden)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private class RecordingKeyboardController : SoftwareKeyboardController {
        var hidden = false
        override fun show() = Unit
        override fun hide() { hidden = true }
    }

    @Implements(WebView::class)
    class WebViewWithNativeFocus : ShadowWebView() {
        @RealObject private lateinit var web: WebView

        // The stub provider skips the View superclass calls that Chromium makes.
        private val access by lazy {
            Class.forName("android.webkit.WebView\$PrivateAccess")
                .getDeclaredConstructor(WebView::class.java).newInstance(web)
        }

        @Implementation
        protected fun setFrame(left: Int, top: Int, right: Int, bottom: Int): Boolean {
            val int = Int::class.javaPrimitiveType
            return access.javaClass.getMethod("super_setFrame", int, int, int, int)
                .invoke(access, left, top, right, bottom) as Boolean
        }

        @Implementation
        protected fun requestFocus(direction: Int, previousRect: Rect?): Boolean =
            access.javaClass.getMethod("super_requestFocus", Int::class.javaPrimitiveType, Rect::class.java)
                .invoke(access, direction, previousRect) as Boolean
    }

    @Test fun secondTapWhileFocusedCollapsesToACaret() {
        val url = "https://example.org/"
        val session = sessionAt(url)
        show(session)

        tapUrl()
        assertEquals(TextRange(0, url.length), selection())

        tapUrl()
        assertTrue(selection().collapsed)
    }
}

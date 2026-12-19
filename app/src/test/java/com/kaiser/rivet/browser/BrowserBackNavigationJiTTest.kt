package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.ui.browser.BrowserScreen
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserBackNavigationJiTTest {
    @get:Rule val compose = createComposeRule()
    private val previous = "https://example.test/previous"
    private val current = "https://example.test/current"

    private inner class HistoryPage(app: Application) : WebView(app) {
        var live = current
        var historyBacks = 0
        override fun getUrl(): String = live
        override fun getTitle(): String = "Fixture"
        override fun canGoBack(): Boolean = live == current
        override fun goBack() {
            historyBacks++
            live = previous
            webViewClient.onPageFinished(this, previous)
        }
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun backAffordanceAndSystemBackLeaveTheBrowserForRivet() {
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        val session = BrowserSession(app, null)
        val dispatcher = AtomicReference<OnBackPressedDispatcher>()
        var closed = 0
        var history: HistoryPage? = null
        try {
            val view = HistoryPage(app).also { history = it }
            view.layout(0, 0, 800, 1200)
            session.attach(view)
            view.webViewClient.onPageStarted(view, current, null)
            view.webViewClient.onPageFinished(view, current)
            session.watch()
            assertTrue(session.state.value.visible)
            assertTrue(session.state.value.pageReady)
            compose.setContent {
                dispatcher.set(LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher)
                BrowserScreen(session, onClose = { closed++ }, browserSettings = null, hostContent = {})
            }
            compose.onNodeWithContentDescription("Back to Rivet").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(1, closed) }
            compose.runOnIdle { requireNotNull(dispatcher.get()).onBackPressed() }
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.runOnIdle {
                assertEquals("system Back must leave the browser for Rivet", 2, closed)
                assertEquals("system Back must not navigate browser history first", 0, view.historyBacks)
                assertEquals(current, view.live)
            }
        } finally {
            history?.let { page -> session.onRendererReleased(page) { session.releaseRenderer(page) } }
            runBlocking { session.awaitPendingWorkForTest() }
        }
    }
}

package com.kaiser.rivet.ui.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.browser.BrowserChatPage
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.browser.BrowserUiState
import com.kaiser.rivet.ui.chat.LiveBrowserCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BrowserHandoffTest {
    @get:Rule val compose = createComposeRule()
    private val label = "Open in my browser"
    private val launched = mutableListOf<Intent>()
    private val session by lazy { BrowserSession(RuntimeEnvironment.getApplication(), null) }

    private fun show(noBrowser: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            val base = LocalContext.current
            val tapContext = remember(base) {
                object : ContextWrapper(base) {
                    override fun startActivity(intent: Intent) {
                        launched += intent
                        if (noBrowser) throw ActivityNotFoundException()
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides tapContext) { content() }
        }
        compose.runOnIdle { assertTrue("composing must not launch any intent", launched.isEmpty()) }
    }

    private fun assertDefaultBrowserIntent(url: String) {
        val intent = launched.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        val selector = requireNotNull(intent.selector)
        assertTrue(selector.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertFalse("do not resolve against a verified app link", intent.data?.host == selector.data?.host)
        assertNull(intent.extras)
    }

    @Test fun chatPreviewHandsOffTheDisplayedPageOnlyWhenTapped() {
        val url = mutableStateOf("https://example.org/first")
        val before = session.state.value
        show { LiveBrowserCard(session, BrowserUiState(chatPage = BrowserChatPage(url.value))) }
        val latest = "https://example.org/agent-result?q=2#answer"
        compose.runOnIdle { url.value = latest }
        compose.runOnIdle { assertTrue(launched.isEmpty()) }
        compose.onNodeWithText(label).performClick()
        compose.runOnIdle {
            assertDefaultBrowserIntent(latest)
            assertEquals(before, session.state.value)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun mutableBrowserState() = BrowserSession::class.java.getDeclaredField("_state").let {
        it.isAccessible = true
        it.get(session) as MutableStateFlow<BrowserUiState>
    }

    @Test fun fullBrowserHandsOffALocalPreviewInOneTapWithoutLeavingThePage() {
        val url = "http://127.0.0.1:8123/index.html?run=4"
        val state = mutableBrowserState()
        state.value = state.value.copy(visible = true, url = url, pageReady = true)
        val before = state.value
        show { BrowserScreen(session, onClose = { error("Unexpected navigation") }, browserSettings = null, hostContent = {}) }
        compose.onNodeWithContentDescription(label).performClick()
        compose.runOnIdle {
            assertDefaultBrowserIntent(url)
            assertEquals(before, state.value)
        }
    }

    @Test fun rendererFailureOffersSettingsWithoutLaunchingOrTransferringPage() {
        val state = mutableBrowserState()
        state.value = state.value.copy(visible = true, url = "https://private.example/unfinished",
            error = "The page renderer stopped.", errorRetry = true)
        show {
            BrowserScreen(session, onClose = { error("Unexpected navigation") },
                browserSettings = { Text("Browser engine choice") }, hostContent = {})
        }
        compose.onNodeWithText("Browser engine choice").assertDoesNotExist()
        compose.onNodeWithText("Browser settings").performClick()
        compose.onNodeWithText("Browser engine choice").assertExists()
        compose.runOnIdle {
            assertEquals("https://private.example/unfinished", session.state.value.url)
            assertTrue(launched.isEmpty())
        }
    }

    private fun attachPage(first: String, live: () -> String): WebView {
        val app: Application = RuntimeEnvironment.getApplication()
        val memory = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(memory).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        return object : WebView(app) {
            override fun getUrl() = live()
            override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
                callback?.onReceiveValue("null")
            }
        }.also { view ->
            view.layout(0, 0, 720, 1480)
            session.attach(view)
            view.webViewClient.onPageFinished(view, first)
        }
    }

    @Test fun historyOnlyNavigationHandsOffTheLivePathOnEachTap() {
        val first = "https://example.org/dataset"
        var live = first
        val view = attachPage(first) { live }
        try {
            session.watch()
            show { BrowserScreen(session, onClose = { error("Unexpected navigation") }, browserSettings = null, hostContent = {}) }
            for (path in listOf("/results", "/sort?order=recent#last")) {
                compose.runOnIdle {
                    live = first + path
                    view.webViewClient.doUpdateVisitedHistory(view, live, false)
                    assertTrue(launched.isEmpty())
                }
                val before = session.state.value
                assertTrue("Expected an attached, ready renderer: $before", before.pageReady && !before.teardownRequested)
                compose.onNodeWithContentDescription(label).performClick()
                compose.runOnIdle {
                    assertDefaultBrowserIntent(live)
                    assertEquals(live, session.state.value.url)
                    assertEquals(before, session.state.value)
                    launched.clear()
                }
            }
            compose.runOnIdle { live = "file:///not-a-web-page" }
            compose.onNodeWithContentDescription(label).performClick()
            compose.runOnIdle { assertTrue(launched.isEmpty()) }
        } finally {
            runBlocking { session.awaitPendingWorkForTest() }
        }
    }

    @Test fun historyUpdatesFollowTheVisualPreviewButNotAnUnrelatedReaderCard() {
        val first = "https://example.org/dataset"
        var live = first
        val view = attachPage(first) { live }
        try {
            session.beginAgentRun("project")
            val state = mutableBrowserState()
            state.value = state.value.copy(chatPage = BrowserChatPage(first))
            show { LiveBrowserCard(session, session.state.collectAsState().value) }
            val reader = "https://other.example/doc.txt"
            for (expected in listOf("$first/results", reader)) {
                compose.runOnIdle {
                    if (expected == reader) state.value = state.value.copy(chatPage = BrowserChatPage(reader))
                    live += "/results"
                    view.webViewClient.doUpdateVisitedHistory(view, live, false)
                    assertTrue(launched.isEmpty())
                }
                compose.onNodeWithText(label).performClick()
                compose.runOnIdle {
                    assertDefaultBrowserIntent(expected)
                    assertEquals(expected, state.value.chatPage?.url)
                    launched.clear()
                }
            }
        } finally {
            runBlocking { session.awaitPendingWorkForTest() }
        }
    }

    @Test fun nonWebAndCredentialUrlsCannotBeHandedOff() {
        val url = mutableStateOf("about:blank")
        show { LiveBrowserCard(session, BrowserUiState(chatPage = BrowserChatPage(url.value))) }
        for (bad in listOf("about:blank", "file:///tmp/x", "javascript:alert(1)", "intent://example.org",
            "https://name:password@example.org")) {
            compose.runOnIdle { url.value = bad }
            compose.onNodeWithText(label).assertIsNotEnabled()
        }
        compose.runOnIdle { assertTrue(launched.isEmpty()) }
    }

    @Test fun missingBrowserLeavesThePreviewAloneAndExplainsTheFailure() {
        val before = session.state.value
        show(noBrowser = true) {
            LiveBrowserCard(session, BrowserUiState(chatPage = BrowserChatPage("https://example.org")))
        }
        compose.onNodeWithText(label).performClick()
        compose.runOnIdle {
            assertEquals("No browser is available.", ShadowToast.getTextOfLatestToast())
            assertEquals(before, session.state.value)
        }
    }
}

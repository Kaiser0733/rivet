package com.kaiser.rivet.ui.browser

import android.app.ActivityManager
import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kaiser.rivet.browser.BrowserDriving
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.browser.BrowserUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class BrowserUiErrorJiTTest {
    @get:Rule val compose = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun state(session: BrowserSession) =
        BrowserSession::class.java.getDeclaredField("_state").let {
            it.isAccessible = true
            it.get(session) as MutableStateFlow<BrowserUiState>
        }

    @Test fun pageBackFailureShowsATruthfulErrorInsteadOfDoingNothing() {
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        val session = BrowserSession(app, null)
        try {
            state(session).value = state(session).value.copy(
                visible = true, url = "https://example.test/", pageReady = true,
                rendererVisible = false, activeWindowId = "window", driving = BrowserDriving.Agent,
            )
            compose.setContent {
                BrowserScreen(session, onClose = {}, browserSettings = null, hostContent = {})
            }
            compose.onNodeWithContentDescription("Page back").performClick()
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("There is no previous page in this window.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("There is no previous page in this window.").assertIsDisplayed()
        } finally {
            compose.runOnIdle { }
            runBlocking { session.awaitPendingWorkForTest() }
        }
    }
}

package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Looper
import android.webkit.WebView
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createComposeRule
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.ui.browser.BrowserHost
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowWebView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [KidRendererHostJiTTest.FailingWebView::class])
class KidRendererHostJiTTest {
    @get:Rule val compose = createComposeRule()

    @Implements(WebView::class)
    class FailingWebView : ShadowWebView() {
        @Implementation
        protected fun __constructor__(context: Context) {
            attempts++
            throw fault
        }

        companion object {
            lateinit var fault: Throwable
            var attempts = 0
        }
    }

    private fun trial(fault: Throwable): Pair<JSONObject, String?> {
        val app = RuntimeEnvironment.getApplication() as Application
        val manager = app.getSystemService(ActivityManager::class.java)!!
        Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 1024L shl 20 })
        FailingWebView.fault = fault
        FailingWebView.attempts = 0
        val session = BrowserSession(app, null)
        session.beginAgentRun("live job")
        var result: JSONObject? = null
        compose.setContent {
            LaunchedEffect(session) {
                val call = AgentToolCall("open", "browser_open",
                    """{"mode":"visual","url":"https://example.test/jobs/live"}""")
                result = JSONObject(BrowserTools(session).prepare(call)!!.execute().content)
            }
            BrowserHost(session)
        }
        compose.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            result != null
        }
        assertEquals("The constructor must be attempted exactly twice (one retry)", 2, FailingWebView.attempts)
        assertFalse(session.state.value.rendererVisible)
        assertEquals("live job", session.state.value.watchSessionId)
        assertEquals("https://example.test/jobs/live", session.state.value.chatPage?.url)
        return checkNotNull(result) to session.state.value.chatBrowserError
    }

    @Test fun actualWebViewAllocationFailureReachesTheToolAndChatCard() {
        val (result, card) = trial(OutOfMemoryError("fixture"))
        assertEquals("browser_renderer_oom", result.getString("error"))
        assertTrue(result.getString("detail").contains("memory", true))
        assertTrue(card.orEmpty().contains("close", true))
    }

    @Test fun aProviderFailureIsStillNotAnOutOfMemoryDiagnosis() {
        val (result, card) = trial(IllegalStateException("fixture provider not ready"))
        assertEquals("browser_renderer_unavailable", result.getString("error"))
        assertFalse(result.getString("detail").contains("low memory", true))
        assertNotNull(card)
    }
}

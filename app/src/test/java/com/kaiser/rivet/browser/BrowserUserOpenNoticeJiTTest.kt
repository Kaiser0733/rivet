package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserUserOpenNoticeJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var view: WebView
    private val url = "https://example.test/open"

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        view = object : WebView(app) {
            var location: String? = null
            override fun loadUrl(url: String) {
                location = url
                webViewClient.onPageStarted(this, url, null)
                webViewClient.onPageFinished(this, url)
            }
            override fun getUrl() = location
        }.apply {
            layout(0, 0, 1, 1)
            session.attach(this)
        }
        BrowserSession::class.java.getDeclaredField("activeUrl").apply {
            isAccessible = true
            set(session, url)
        }
    }

    @After fun finish() {
        session.endSession()
        session.onRendererReleased(view) { session.releaseRenderer(view) }
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    @Test fun aUserOpenFailureShowsTheScreenNoticeNotDeveloperText() = runTest {
        session.userOpen()
        runCurrent()
        advanceTimeBy(4_500)
        runCurrent()
        val error = session.state.value.error
        assertNotNull("an unusable viewport must surface an error", error)
        assertFalse(error!!, error.contains("browser_reset("))
        assertFalse(error, error.contains("browser_"))
    }
}

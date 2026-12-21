package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.ValueCallback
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
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
class BrowserTabLoadJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var view: Page
    private var currentPage: Page? = null
    private val firstUrl = "https://example.test/first"
    private val secondUrl = "https://example.test/second"

    private inner class Page : WebView(app) {
        var location: String? = null
        val loads = mutableListOf<String>()
        var hold = false
        var stops = 0

        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageStarted(this, url, null)
            if (!hold) webViewClient.onPageFinished(this, url)
        }

        override fun getUrl() = location
        override fun getTitle() = "Tab"
        override fun stopLoading() { stops++ }

        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            val value = when {
                script.contains("outerHTML") ->
                    JSONObject.quote("<html><body><article><p>${"log ".repeat(80)}</p></article></body></html>")
                script.contains("document.querySelectorAll('*')") ->
                    JSONObject.quote("""{"nodes":1,"canvas":false}""")
                script.contains("a,button,input") -> JSONObject.quote("[]")
                else -> "null"
            }
            callback.onReceiveValue(value)
        }
    }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        view = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
        }
        currentPage = view
    }

    @After fun finish() {
        session.endSession()
        currentPage?.let { page -> session.onRendererReleased(page) { session.releaseRenderer(page) } }
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    @Test fun aTabSwitchLoadThatNeverFinishesTimesOutAndShowsTheError() = runTest {
        session.openVisual(firstUrl, userInitiated = true)
        val first = session.state.value.activeWindowId!!
        session.openVisual(secondUrl, newWindow = true, userInitiated = true)
        assertTrue(session.state.value.activeWindowId != first)

        view.hold = true
        view.stops = 0
        session.selectWindow(first)
        runCurrent()
        advanceTimeBy(30_001)
        runCurrent()

        val error = session.state.value.error
        assertNotNull("a tab switch must not hang silently", error)
        assertTrue(error!!, error.contains("30s") || error.contains("did not finish", ignoreCase = true))
        assertTrue("stuck navigation must be stopped", view.stops > 0)
    }

    @Test fun selectingATabWithNoLiveRendererStartsItsPage() = runTest {
        session.openVisual(firstUrl, userInitiated = true)
        val first = session.state.value.activeWindowId!!
        session.openVisual(secondUrl, newWindow = true, userInitiated = true)
        assertTrue(session.state.value.visible)
        session.requestRendererTeardown()
        session.onRendererReleased(view) { session.releaseRenderer(view) }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(session.state.value.visible)

        session.selectWindow(first)
        runCurrent()
        val fresh = Page().apply {
            layout(0, 0, 800, 1200)
            session.attach(this)
            right = 800
            bottom = 1200
        }
        currentPage = fresh
        runCurrent()
        advanceTimeBy(50)
        runCurrent()

        assertEquals("url=${session.state.value.url} error=${session.state.value.error} ready=${session.state.value.pageReady}", listOf(firstUrl), fresh.loads)
        assertTrue(session.state.value.pageReady)
        assertTrue(session.state.value.rendererVisible)
    }
}

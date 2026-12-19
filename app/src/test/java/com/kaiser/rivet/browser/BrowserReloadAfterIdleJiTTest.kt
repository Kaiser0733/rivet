package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.webkit.ValueCallback
import android.webkit.WebView
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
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
import org.junit.Assert.assertNull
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
class BrowserReloadAfterIdleJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private val url = "https://example.test/after-idle"

    private inner class Page : WebView(app) {
        var location: String? = null
        val loads = mutableListOf<String>()
        var reloads = 0
        var reloadFinishes = false
        var stops = 0
        override fun getUrl(): String? = location
        override fun getTitle(): String = "Fixture"
        override fun loadUrl(url: String) {
            loads += url
            location = url
            webViewClient.onPageStarted(this, url, null)
            webViewClient.onPageFinished(this, url)
        }
        override fun reload() {
            reloads++
            if (reloadFinishes && location != null) {
                webViewClient.onPageStarted(this, location, null)
                webViewClient.onPageFinished(this, location)
            }
        }
        override fun stopLoading() { stops++ }
        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) =
            callback.onComplete(requestId)
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            callback?.onReceiveValue(JSONObject.quote("""{"nodes":1,"canvas":false}"""))
        }
    }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private suspend fun TestScope.loadInitialPage(): Page {
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            session.openVisual(url, userInitiated = false)
        }
        runCurrent()
        val page = Page().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }
        runCurrent()
        opening.await()
        assertTrue(session.state.value.pageReady)
        return page
    }

    @Test fun reloadAfterIdleTeardownLoadsOnceInsteadOfLeavingBlank() = runTest {
        val old = loadInitialPage()
        session.close()
        advanceTimeBy(BrowserIdleTimer.IDLE_MS + 1)
        runCurrent()
        assertTrue("idle must have requested teardown", session.state.value.teardownRequested)
        session.onRendererReleased(old) { session.releaseRenderer(old) }
        runCurrent()
        assertFalse(session.state.value.rendererVisible)
        assertFalse(session.state.value.pageReady)

        val reloading = async(start = CoroutineStart.UNDISPATCHED) { session.reload() }
        runCurrent()
        val fresh = Page().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }
        runCurrent()
        assertEquals(url, reloading.await())
        assertTrue("reload after idle left the page not ready", session.state.value.pageReady)
        assertNull("reload after idle left an error behind", session.state.value.error)
        assertEquals(listOf(url), fresh.loads)
        assertEquals("reload after idle must not issue a second load", 0, fresh.reloads)
    }

    @Test fun reloadThatNeverFinishesTimesOutWithNamedErrorInsteadOfSilentBlank() = runTest {
        val page = loadInitialPage()
        val reloading = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.reload() } }
        runCurrent()
        assertEquals(1, page.reloads)
        assertFalse("reload returned before the page finished", reloading.isCompleted)
        advanceTimeBy(30_001)
        runCurrent()
        val failure = reloading.await().exceptionOrNull() as? BrowserFailure
        assertNotNull("a stuck reload must fail loudly", failure)
        assertEquals("browser_timeout", failure?.code)
        assertTrue(failure?.message.orEmpty().contains("30s"))
        assertTrue("stuck navigation must be stopped", page.stops > 0)
        assertFalse(session.state.value.pageReady)

        session.onRendererReleased(page) { session.releaseRenderer(page) }
        runCurrent()
        val retry = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.reload() } }
        runCurrent()
        val fresh = Page().apply {
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }
        runCurrent()
        assertEquals(url, retry.await().getOrNull())
        assertTrue("retry after timeout must load the page", session.state.value.pageReady)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun reloadOnALivePageWaitsForItsCompletionAndBecomesReady() = runTest {
        val page = loadInitialPage()
        page.reloadFinishes = true
        val reloading = async(start = CoroutineStart.UNDISPATCHED) { session.reload() }
        runCurrent()
        assertEquals(url, reloading.await())
        assertEquals(1, page.reloads)
        assertTrue(session.state.value.pageReady)
        assertNull(session.state.value.error)
    }
}

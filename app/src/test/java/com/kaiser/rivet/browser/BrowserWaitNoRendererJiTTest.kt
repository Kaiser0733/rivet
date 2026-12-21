package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class BrowserWaitNoRendererJiTTest {
    private lateinit var session: BrowserSession

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 300L shl 20 })
        session = BrowserSession(app, null)
    }

    @After fun finish() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    @Test fun anExactUrlWaitMatchesTheReaderPageWithoutStartingARenderer() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody("job log line"))
            val url = server.url("/job.log").toString()
            val opened = session.openText(url)
            assertFalse(opened.needsRenderer)
            assertFalse(session.state.value.rendererVisible)
            val result = session.waitFor(
                BrowserWaitCondition(selector = null, text = null, url = opened.url, gone = false,
                    networkIdle = false, js = null),
                timeoutMs = 500,
                pollMs = 50,
            )
            assertTrue(result.matched)
            assertFalse(session.state.value.rendererVisible)
        }
    }

    @Test fun aThinPageIsReadableWhenTheTierBlocksTheRenderer() = runBlocking {
        val body = "Short page body."
        val reader = fixtureReader("<html><body><p>$body</p></body></html>")
        BrowserSession::class.java.getDeclaredField("readerService").apply {
            isAccessible = true
            set(session, reader)
        }
        val opened = session.openText("https://example.test/thin")
        assertTrue("the fixture must need a renderer", opened.needsRenderer)
        assertEquals(BrowserTier.NoRenderer, session.state.value.tier)
        assertFalse(session.state.value.rendererVisible)
        assertTrue(session.read().text.contains(body))
        assertTrue(session.find("Short").isNotEmpty())
    }
}

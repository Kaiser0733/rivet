package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.webkit.WebView
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class BrowserSessionPaintSamplingTest {
    private suspend fun withSession(
        dispatcher: TestDispatcher,
        check: suspend (Application, BrowserSession) -> Unit,
    ) {
        Dispatchers.setMain(dispatcher)
        try {
            val app: Application = RuntimeEnvironment.getApplication()
            val session = BrowserSession(app, models = null)
            try {
                check(app, session)
            } finally {
                // endSession drops job references and starts its own teardown watchdog.
                session.awaitPendingWorkForTest()
                session.endSession()
                session.awaitPendingWorkForTest()
                app.unregisterComponentCallbacks(session)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun sample(check: suspend (Application, BrowserSession) -> Unit) =
        runBlocking { withSession(UnconfinedTestDispatcher(), check) }

    private fun attachSizedWebView(app: Application, session: BrowserSession): WebView {
        val webView = WebView(app)
        webView.layout(0, 0, 128, 128)
        session.attach(webView)
        // samplePaint reads view.width/height, which are frame fields rather than
        // measured dimensions. Pin the frame explicitly after attach.
        webView.right = 128
        webView.bottom = 128
        return webView
    }

    private fun writeStripedShot(dir: File, name: String, offset: Int): BrowserShot {
        dir.mkdirs()
        val file = File(dir, name)
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        for (y in 0 until 128) {
            val color = if ((y + offset) % 2 == 0) Color.BLUE else Color.YELLOW
            for (x in 0 until 128) {
                bmp.setPixel(x, y, color)
            }
        }
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        return BrowserShot(file.absolutePath, 128, 128)
    }

    @Test fun leavingReaderDuringTheNextLoadDoesNotReloadThePreviousPage() = runTest {
        withSession(StandardTestDispatcher(testScheduler)) { app, session ->
            val manager = requireNotNull(app.getSystemService(ActivityManager::class.java))
            Shadow.extract<ShadowActivityManager>(manager).setMemoryInfo(
                ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
            session.userOpen()
            val view = attachSizedWebView(app, session)
            val oldUrl = "https://example.com/first"
            val nextUrl = "https://example.com/second"
            view.loadUrl(oldUrl)
            view.webViewClient.onPageStarted(view, oldUrl, null)
            view.webViewClient.onPageFinished(view, oldUrl)
            assertTrue(session.state.value.pageReady)
            view.loadUrl(nextUrl)
            view.webViewClient.onPageStarted(view, nextUrl, null)
            assertFalse(session.state.value.pageReady)
            var captures = 0
            session.paintJsEvaluator = { _, script -> if ("innerText.length" in script) "120" else "0" }
            session.paintCapture = {
                captures++
                null
            }

            session.hideReader()
            testScheduler.advanceTimeBy(1_500)
            assertEquals(0, captures)
            assertEquals(nextUrl, view.url)
        }
    }

    @Test fun healthyScrollablePageSamplesBeforeRestoringScrollAndReturnsPainted() = sample { app, session ->
        attachSizedWebView(app, session)

        val scrollY = AtomicInteger(0)
        val shotCounter = AtomicInteger(0)
        val shotsDir = File(app.cacheDir, "test-paint-shots-${System.nanoTime()}")
        val capturedAtScroll = mutableListOf<Int>()

        session.paintJsEvaluator = { _, script ->
            when {
                script.contains("innerText.length") -> "120"
                script == "window.scrollY" -> scrollY.get().toString()
                script.startsWith("window.scrollBy(") -> {
                    val match = Regex("""window\.scrollBy\(0,\s*(-?\d+)\)""").find(script)
                    val delta = match?.groupValues?.get(1)?.toInt() ?: 0
                    scrollY.set((scrollY.get() + delta).coerceAtLeast(0))
                    "null"
                }
                else -> "null"
            }
        }
        session.paintCapture = { _ ->
            val y = scrollY.get()
            capturedAtScroll += y
            writeStripedShot(shotsDir, "shot-${shotCounter.incrementAndGet()}.png", offset = y)
        }

        val verdict = session.samplePaint("https://example.com/scrollable")
        assertEquals(PaintVerdict.Painted, verdict)
        assertEquals(listOf(0, 1), capturedAtScroll)
        assertEquals(0, scrollY.get())

        shotsDir.deleteRecursively()
    }

    @Test fun darkWebGlCanvasIsNeverDeclaredBlankOrStale() = sample { app, session ->
        attachSizedWebView(app, session)
        var shots = 0
        val shotsDir = File(app.cacheDir, "test-paint-webgl-${System.nanoTime()}")
        session.paintJsEvaluator = { _, script ->
            when {
                script.contains("innerText.length") -> "120"
                script.contains("getBoundingClientRect") -> "\"true\""
                script == "window.scrollY" -> "0"
                else -> "null"
            }
        }
        session.paintCapture = { _ ->
            shotsDir.mkdirs()
            val file = File(shotsDir, "shot-${++shots}.png")
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(5, 5, 10))
            FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
            bmp.recycle()
            BrowserShot(file.absolutePath, 64, 64)
        }
        assertEquals(PaintVerdict.Unknown, session.samplePaint("http://127.0.0.1:4310/"))
        shotsDir.deleteRecursively()
    }

    @Test fun wedgedScrollablePageWithIdenticalPixelsReportsStale() = sample { app, session ->
        attachSizedWebView(app, session)

        val scrollY = AtomicInteger(0)
        val shotCounter = AtomicInteger(0)
        val shotsDir = File(app.cacheDir, "test-paint-stale-${System.nanoTime()}")

        session.paintJsEvaluator = { _, script ->
            when {
                script.contains("innerText.length") -> "120"
                script == "window.scrollY" -> scrollY.get().toString()
                script.startsWith("window.scrollBy(") -> {
                    val match = Regex("""window\.scrollBy\(0,\s*(-?\d+)\)""").find(script)
                    val delta = match?.groupValues?.get(1)?.toInt() ?: 0
                    scrollY.set((scrollY.get() + delta).coerceAtLeast(0))
                    "null"
                }
                else -> "null"
            }
        }
        // Always emit identical pixels regardless of scrollY to simulate a wedged surface.
        session.paintCapture = { _ ->
            writeStripedShot(shotsDir, "shot-${shotCounter.incrementAndGet()}.png", offset = 0)
        }

        val verdict = session.samplePaint("https://example.com/wedged")
        assertEquals(PaintVerdict.Stale, verdict)
        assertEquals(0, scrollY.get())

        shotsDir.deleteRecursively()
    }
}

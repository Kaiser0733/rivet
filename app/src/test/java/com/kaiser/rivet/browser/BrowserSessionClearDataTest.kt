package com.kaiser.rivet.browser

import android.app.Application
import android.webkit.WebView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserSessionClearDataTest {
    @Test fun clearBrowserDataWipesSnapshotFilesAndInMemoryTabsState() {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = BrowserSession(app, models = null)
        session.newWindow()
        assertFalse(session.state.value.windows.isEmpty())
        val snapshotsDir = File(app.filesDir, "browser-snapshots")
        assertTrue(snapshotsDir.exists())

        session.clearBrowserData()

        assertTrue(session.state.value.windows.isEmpty())
        assertTrue(session.state.value.domains.isEmpty())
        assertNull(session.state.value.activeWindowId)
        assertEquals("", session.state.value.url)
        assertFalse(snapshotsDir.exists() && snapshotsDir.listFiles()?.isNotEmpty() == true)
    }

    @Test fun clearingBrowserDataAlsoTearsDownTheLiveRenderer() {
        val app: Application = RuntimeEnvironment.getApplication()
        val session = BrowserSession(app, models = null)
        val view = WebView(app)
        view.layout(0, 0, 800, 1200)
        session.attach(view)
        assertTrue(session.state.value.rendererVisible)

        session.clearBrowserData()

        assertTrue("clear data must release the loaded page", session.state.value.teardownRequested)
        session.onRendererReleased(view) { session.releaseRenderer(view) }
        assertFalse(session.state.value.rendererVisible)
        assertEquals("Browser data cleared.", session.state.value.notice)
    }
}

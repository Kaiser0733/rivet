package com.kaiser.rivet.browser

import android.app.Application
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserProjectScopeTest {
    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun switchingProjectsAndRestartingRestoresTheActiveTabAndPage() {
        val app: Application = RuntimeEnvironment.getApplication()
        val project = "active-page-project"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(project.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        val snapshots = BrowserSnapshotStore(File(app.filesDir, "browser-snapshots/$digest"))
        val page = "https://example.invalid/current"
        snapshots.save(BrowserSnapshot("active", historyUrls = listOf("https://example.invalid/previous", page),
            historyIndex = 1, lastUsedAt = 1))
        snapshots.save(BrowserSnapshot("other", historyUrls = listOf("https://other.invalid/"), lastUsedAt = 2))
        val session = BrowserSession(app, models = null)
        session.bindProject(project)
        session.selectWindow("active")
        session.bindProject("another-project")
        session.newWindow()
        session.bindProject(project)
        assertEquals("active", session.state.value.activeWindowId)
        assertEquals(page, session.state.value.url)
        val restarted = BrowserSession(app, models = null)
        restarted.bindProject(project)
        assertEquals("active", restarted.state.value.activeWindowId)
        assertEquals(page, restarted.state.value.url)
    }

    @Test fun blankTabsClearThePreviousErrorAndCanBeReopened() {
        val session = BrowserSession(RuntimeEnvironment.getApplication(), models = null)
        session.userOpen()
        session.showError(BrowserFailure("browser_invalid_url", "That page has no host."))
        session.newWindow()
        org.junit.Assert.assertNull(session.state.value.error)
        val blank = requireNotNull(session.state.value.activeWindowId)
        session.newWindow()
        session.selectWindow(blank)
        session.close()
        session.userOpen()
        assertEquals("", session.state.value.url)
        org.junit.Assert.assertNull(session.state.value.error)
        assertTrue(session.state.value.visible)
    }

    @Test fun savedTabWithoutALiveRendererClosesAtTheRoot() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = projectSnapshots(app, "released-browser-back")
        val page = "https://example.invalid/current"
        store.save(BrowserSnapshot("tab", historyUrls = listOf("https://example.invalid/previous", page),
            historyIndex = 1))
        val session = BrowserSession(app, models = null)
        session.bindProject("released-browser-back")
        assertEquals(page, session.state.value.url)

        val failure = withTimeout(1_000) {
            runCatching { session.back(userInitiated = true) }.exceptionOrNull() as? BrowserFailure
        }
        assertEquals("browser_no_back", failure?.code)
        assertFalse(session.state.value.rendererVisible)
        org.junit.Assert.assertNull(session.state.value.error)
    }

    @Test fun backTraversesNativeHistoryWithoutLoadingSavedUrls() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val manager = requireNotNull(app.getSystemService(android.app.ActivityManager::class.java))
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowActivityManager>(manager)
            .setMemoryInfo(android.app.ActivityManager.MemoryInfo().apply {
                availMem = 4096L * 1024 * 1024
                totalMem = 5120L * 1024 * 1024
            })
        val project = "native-history"
        val store = projectSnapshots(app, project)
        val home = "https://www.google.com/"
        val results = "https://www.google.com/search?q=cats"
        val article = "https://example.invalid/"
        val redirectedHome = "https://www.google.com/?restored=1"
        store.save(BrowserSnapshot("tab", historyUrls = listOf(home, results, article), historyIndex = 2))
        val session = BrowserSession(app, models = null)
        session.bindProject(project)
        val loads = mutableListOf<String>()
        val stack = listOf(redirectedHome, results, article)
        var position = stack.lastIndex
        val view = object : android.webkit.WebView(app) {
            override fun canGoBack() = position > 0
            override fun canGoForward() = position < stack.lastIndex

            override fun goBack() {
                position--
                webViewClient.doUpdateVisitedHistory(this, stack[position], false)
                webViewClient.onPageFinished(this, stack[position])
            }

            override fun goForward() {
                position++
                webViewClient.doUpdateVisitedHistory(this, stack[position], false)
            }

            override fun loadUrl(url: String) {
                loads += url
                webViewClient.onPageFinished(this, if (url == home) redirectedHome else url)
            }
        }
        session.attach(view)
        assertEquals(results, session.back(userInitiated = true))
        assertEquals(redirectedHome, session.back(userInitiated = true))
        assertEquals(0, position)
        assertTrue("Back must not issue a load", loads.isEmpty())
        assertEquals(redirectedHome, store.load("tab")?.currentUrl)
        assertEquals("browser_no_back", (runCatching { session.back() }.exceptionOrNull() as? BrowserFailure)?.code)
        assertEquals(results, session.forward())

        session.requestRendererTeardown()
        assertEquals("browser_no_back", (runCatching { session.back() }.exceptionOrNull() as? BrowserFailure)?.code)
        org.junit.Assert.assertNull(session.state.value.error)
    }

    private fun projectSnapshots(app: Application, project: String): BrowserSnapshotStore {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(project.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        return BrowserSnapshotStore(File(app.filesDir, "browser-snapshots/$digest"))
    }

    @Test fun bindingAnotherProjectClearsTransientStateAndSwapsSnapshotStores() {
        val app: Application = RuntimeEnvironment.getApplication()
        val root = File(app.filesDir, "browser-snapshots")
        root.deleteRecursively()
        val session = BrowserSession(app, models = null)
        session.bindProject("A")
        session.newWindow()
        val windowA = session.state.value.activeWindowId
        assertTrue(windowA != null)
        session.bindProject("B")
        assertEquals("B", session.projectKey)
        assertTrue(session.state.value.windows.isEmpty())
        assertTrue(session.state.value.domains.isEmpty())
        assertEquals("", session.state.value.url)
        session.bindProject("A")
        assertEquals("A", session.projectKey)
        assertTrue(session.state.value.windows.isNotEmpty())
        assertTrue(root.listFiles().orEmpty().size >= 2)
    }

    @Test fun clearingOneProjectDoesNotDeleteAnotherProjectsSnapshotDirectory() {
        val app: Application = RuntimeEnvironment.getApplication()
        val root = File(app.filesDir, "browser-snapshots")
        root.deleteRecursively()
        val session = BrowserSession(app, models = null)
        session.bindProject("A")
        session.newWindow()
        session.bindProject("B")
        session.newWindow()
        session.clearBrowserData()
        assertTrue(session.state.value.windows.isEmpty())
        session.bindProject("A")
        assertTrue("A's snapshots must survive B's clear", session.state.value.windows.isNotEmpty())
        session.bindProject("C")
        assertNotEquals("B", session.projectKey)
        assertFalse(root.listFiles().orEmpty().none { it.isDirectory })
    }
}

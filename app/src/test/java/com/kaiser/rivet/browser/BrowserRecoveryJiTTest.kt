package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserRecoveryJiTTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var tools: BrowserTools
    private val url = "https://example.com/logs#output"

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 1024L shl 20 })
        session = BrowserSession(app, null)
        session.beginAgentRun("chat", "run")
        tools = BrowserTools(session, app, null, null, "run")
    }

    @After fun stop() {
        session.endSession()
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    // WebView callbacks only; no site, model or JS engine.
    private inner class Page(val content: String, val redirect: String? = null, val dieLoading: Boolean = false) : WebView(app) {
        val loads = mutableListOf<String>()
        var readCount = 0
        var reloads = 0
        var historyBack: String? = null
        override fun reload() { reloads++ }
        override fun canGoBack() = historyBack != null
        override fun goBack() {
            val target = historyBack ?: return
            historyBack = null
            location = target
            mainRequest(target)
            webViewClient.onPageFinished(this, target)
        }
        var crashDuringRead = false
        var hydrating = false
        var interruptedActions = 0
        var lastOffset = 0
        var location: String? = null
        var holdNavigation = false
        var holdFrame = false
        var frameRequests = 0
        private var visual: (() -> Unit)? = null

        fun completeFrame() { visual?.invoke() }

        override fun postVisualStateCallback(requestId: Long, callback: VisualStateCallback) {
            frameRequests++
            visual = { callback.onComplete(requestId) }
            if (!holdFrame) completeFrame()
        }

        fun completePage(url: String) {
            location = url
            webViewClient.onPageFinished(this, location)
        }
        private var scroll: View.OnScrollChangeListener? = null
        private var touch: View.OnTouchListener? = null

        override fun setOnTouchListener(listener: View.OnTouchListener?) { touch = listener }
        fun tapPage() {
            val event = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            try { touch?.onTouch(this, event) } finally { event.recycle() }
        }

        fun mainRequest(target: String, method: String = "GET") {
            webViewClient.shouldInterceptRequest(this, object : WebResourceRequest {
                override fun getUrl() = Uri.parse(target)
                override fun isForMainFrame() = true
                override fun isRedirect() = false
                override fun hasGesture() = false
                override fun getMethod() = method
                override fun getRequestHeaders() = emptyMap<String, String>()
            })
        }

        override fun getUrl() = location
        override fun getContentHeight() = 50_000
        override fun setOnScrollChangeListener(l: View.OnScrollChangeListener?) { scroll = l }
        fun move(y: Int) = scroll?.onScrollChange(this, 0, y, 0, 0)
        override fun scrollTo(x: Int, y: Int) { lastOffset = y }

        override fun loadUrl(url: String) {
            loads += url
            location = redirect ?: url
            val networkUrl = location!!.substringBefore('#')
            webViewClient.onPageStarted(this, networkUrl, null)
            mainRequest(networkUrl)
            if (dieLoading) gone() else if (!holdNavigation) completePage(location!!)
        }

        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            when {
                script == "document.readyState" -> callback.onReceiveValue(JSONObject.quote("interactive"))
                "var __src = " in script && "42" in script -> callback.onReceiveValue(JSONObject.quote("""{"ok":true,"value":42}"""))
                "outerHTML" in script -> {
                    readCount++
                    if (crashDuringRead) {
                        gone()
                        return
                    }
                    if (hydrating) return callback.onReceiveValue(JSONObject.quote("<body/>"))
                    callback.onReceiveValue(JSONObject.quote("<main><p>$content ${"log ".repeat(60)}</p></main>"))
                }
                "document.body.innerText" == script -> callback.onReceiveValue(JSONObject.quote(if (hydrating) "" else content))
                "SIDE_EFFECT" in script -> {
                    interruptedActions++
                    gone()
                }
                else -> callback.onReceiveValue("[]")
            }
        }

        fun gone(crash: Boolean = false) {
            assertTrue(webViewClient.onRenderProcessGone(this, object : RenderProcessGoneDetail() {
                override fun didCrash() = crash
                override fun rendererPriorityAtExit() = RENDERER_PRIORITY_IMPORTANT
            }))
        }
    }

    private fun attach(content: String, redirect: String? = null, dieLoading: Boolean = false,
                       initialBlank: Boolean = false) =
        Page(content, redirect, dieLoading).apply {
            hydrating = initialBlank
            layout(0, 0, 800, 1200)
            right = 800
            bottom = 1200
            session.attach(this)
        }

    private suspend fun tool(name: String, args: String = "{}") =
        JSONObject(tools.prepare(AgentToolCall("one", name, args))!!.execute().content)

    private suspend fun open(location: String = url): Page {
        val page = attach("OLD_STEP")
        val result = tool("browser_open", """{"url":"$location","mode":"visual"}""")
        assertFalse(result.toString(), result.has("error"))
        return page
    }

    @Test fun aHistoryBackStillArmsThePaintWatchdogForItsPage() = runTest {
        val page = open()
        session.watch()
        val previous = "https://example.com/previous"
        page.historyBack = previous
        assertEquals(previous, session.back(userInitiated = true))
        var captures = 0
        session.paintJsEvaluator = { _, script -> if ("innerText.length" in script) "5000" else "null" }
        session.paintCapture = {
            val file = File(app.cacheDir, "history-blank-${++captures}.png")
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.WHITE)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            BrowserShot(file.absolutePath, 64, 64)
        }
        testScheduler.advanceTimeBy(1_700)
        assertEquals(1, captures)
    }

    @Test fun aPublicPageReachedByBackStillRecoversAfterRendererDeath() = runTest {
        val old = open()
        session.watch()
        val previous = "https://example.com/previous"
        old.historyBack = previous
        assertEquals(previous, session.back(userInitiated = true))
        assertNull(session.state.value.error)

        old.move(640)
        old.gone()
        assertNull("a safe history page showed the failure banner", session.state.value.error)
        session.onRendererReleased(old) { null }
        val fresh = attach("BACK_RECOVERED")
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf(previous), fresh.loads)
        assertEquals(640, fresh.lastOffset)
        assertTrue(tool("browser_read").optString("text").contains("BACK_RECOVERED"))
    }

    @Test fun memoryDietDoesNotReplayANativePost() = runTest {
        val page = open()
        session.watch()
        page.mainRequest(url, method = "POST")
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 600L shl 20 })
        session.refreshBudget()
        assertEquals(BrowserTier.StrictDiet, session.state.value.tier)
        assertEquals(0, page.reloads)
        assertEquals(listOf(url), page.loads)
    }

    @Test fun aLateFinishCannotCompleteAnotherAppNavigation() = runTest {
        val page = open()
        val destination = "https://example.org/three"
        page.holdNavigation = true
        val opening = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_open",
            """{"url":"$destination","mode":"visual"}""") }
        page.webViewClient.onPageFinished(page, url)
        testScheduler.runCurrent()
        assertFalse(opening.isCompleted)
        assertEquals(destination, session.state.value.url)
        assertFalse(session.state.value.pageReady)
        page.completePage(destination)
        assertFalse(opening.await().has("error"))
        assertEquals(listOf(url, destination), page.loads)
    }

    @Test fun aCommittedUsableDocumentDoesNotNeedTheLastSubresourceToFinish() = runTest {
        val page = attach("LOGS").apply { holdNavigation = true }
        val opening = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_open",
            """{"url":"$url","mode":"visual"}""") }
        page.location = url
        page.webViewClient.onPageCommitVisible(page, url)
        testScheduler.advanceTimeBy(100)
        assertTrue("Usable DOM was not admitted", opening.isCompleted)
        assertFalse(opening.await().has("error"))
        assertEquals(listOf(url), page.loads)
    }

    @Test fun screenshotsTakeTheReplacementFrameWithoutReopeningTheOldView() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val shot = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_shot") }
        val fresh = attach("CURRENT")
        testScheduler.advanceTimeBy(100)
        assertFalse(shot.await().toString(), shot.await().has("error"))
        assertTrue(File(shot.await().getString("path")).isFile)
        assertEquals(1, fresh.frameRequests)
        assertEquals(0, old.frameRequests)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun screenshotsWaitForTheSelectedDocumentAndItsFrame() = runTest {
        val page = open()
        page.holdFrame = true
        val shot = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_shot") }
        testScheduler.runCurrent()
        assertFalse(shot.isCompleted)
        assertEquals(1, page.frameRequests)
        page.completeFrame()
        assertFalse(shot.await().has("error"))
    }

    @Test fun agentScriptThatReturnedMakesTheDocumentUnsafeToReplay() = runTest {
        val page = open()
        val result = tool("browser_eval", """{"expression":"42"}""")
        assertFalse(result.toString(), result.has("error"))
        page.gone()
        session.onRendererReleased(page) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        testScheduler.runCurrent()
        assertTrue("A completed model mutation started a new renderer", read.isCompleted)
        assertTrue(read.await().has("error"))
        assertFalse(session.state.value.rendererVisible)
        assertEquals(listOf(url), page.loads)
    }

    @Test fun publicLookingCredentialedPagePreservesItsCookieButDoesNotReplay() = runTest {
        val page = open()
        session.watch()
        CookieManager.getInstance().setCookie(url, "fixture=retained")
        page.gone()
        session.onRendererReleased(page) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(tool("browser_read").has("error"))
        assertTrue(CookieManager.getInstance().getCookie(url).orEmpty().contains("fixture=retained"))
        assertEquals(listOf(url), page.loads)
    }

    @Test fun idleHumanWatchRecoversASameGetTwiceWithoutHandingBackControl() = runTest {
        var shown = open()
        session.watch()
        session.takeControl()
        ShadowLog.clear()
        repeat(2) { loss ->
            if (loss == 1) session.onAppBackground()
            shown.move(1900 + loss)
            shown.gone(crash = loss == 1)
            assertNull("An idle same-document restore still publishes a red banner", session.state.value.error)
            session.onRendererReleased(shown) { session.releaseRenderer(shown) }
            if (loss == 1) {
                assertFalse(session.state.value.rendererVisible)
                testScheduler.advanceTimeBy(100)
                session.onAppForeground()
            }
            shown = attach("RECOVERED_$loss")
            testScheduler.advanceTimeBy(100)
            assertEquals(listOf(url), shown.loads)
            assertEquals(1900 + loss, shown.lastOffset)
            assertEquals(BrowserDriving.User, session.state.value.driving)
            assertEquals("browser_user_driving", tool("browser_read").optString("state"))
            assertEquals(0, shown.readCount)
        }
        val evidence = ShadowLog.getLogsForTag("BrowserHost").map { it.msg }
        assertTrue(evidence.any { "cause=kill" in it && "priority=important" in it && "webview=" in it })
        assertTrue(evidence.any { "cause=crash" in it && "priority=important" in it })
        assertFalse(evidence.any { ("cause=crash" in it || "cause=kill" in it) && "fixture.invalid" in it })
        session.handBack()
        assertTrue(tool("browser_read").optString("text").contains("RECOVERED_1"))
        assertEquals(1, shown.readCount)
    }

    @Test fun oldHostDisposalCannotTerminateEitherTheSharedOrTheNewLiveProcess() = runTest {
        val priorProcess = Any()
        val activeProcess = Any()
        var process = priorProcess
        val terminated = mutableListOf<Any>()
        session.rendererTerminateSupported = { true }
        session.renderProcessHandleProvider = { process to { terminated.add(it) } }
        val prior = attach("PRIOR")
        process = activeProcess
        val active = open()
        session.onRendererReleased(prior) { session.releaseRenderer(prior) }
        assertTrue("Stale release tried to terminate a renderer", terminated.isEmpty())
        assertTrue(tool("browser_read").optString("text").contains("OLD_STEP"))
        assertEquals(listOf(url), active.loads)
    }

    @Test fun recoveryCommitFromADifferentDocumentCannotReplaceTheTabOrExposeText() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val unexpected = "https://other.invalid/dashboard"
        val fresh = attach("DO_NOT_ADOPT", redirect = unexpected)
        assertTrue(read.await().has("error"))
        assertEquals(url, session.state.value.url)
        assertEquals(0, fresh.readCount)
        assertTrue(session.state.value.teardownRequested)
        session.onRendererReleased(fresh) { session.releaseRenderer(fresh) }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(session.state.value.errorRetry)
    }

    @Test fun successfulReclaimIsSilentBeforeAndAfterRelease() = runTest {
        val old = open()
        session.watch()
        old.gone()
        session.state.value.apply {
            assertNull(error)
            assertFalse(errorRetry)
            assertNull(chatBrowserError)
        }
        session.onRendererReleased(old) { null }
        assertNull(session.state.value.error)
        val fresh = attach("FRESH")
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf(url), fresh.loads)
        assertNull(session.state.value.notice)
        assertNull(session.state.value.error)
        assertTrue(session.state.value.pageReady)
    }

    @Test fun deathWhileTheAppIsStoppedWaitsForForegroundNotAnotherTap() = runTest {
        val old = open()
        session.watch()
        session.onAppBackground()
        old.move(731)
        old.gone()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        testScheduler.advanceTimeBy(15_000)
        assertNull(session.state.value.error)
        session.onAppForeground()
        session.onAppForeground()
        assertTrue(session.state.value.rendererVisible)
        val fresh = attach("FOREGROUND")
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf(url), fresh.loads)
        assertEquals(731, fresh.lastOffset)
        assertTrue(tool("browser_read").optString("text").contains("FOREGROUND"))
    }

    @Test fun aHiddenCommittedPageLostBetweenToolsCanBeReadByTheSameChat() = runTest {
        val old = open()
        session.endAgentRun("run")
        old.gone()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        session.beginAgentRun("chat", "second")
        tools = BrowserTools(session, app, null, null, "second")
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("BETWEEN_TURNS")
        val result = read.await()
        assertTrue(result.toString(), result.optString("text").contains("BETWEEN_TURNS"))
        assertTrue("Restored model work still offers takeover", session.state.value.agentVisualActive)
        assertEquals(listOf(url), fresh.loads)
        assertFalse(session.state.value.visible)
    }

    @Test fun anIdleTabCanBeWatchedAfterTheRunEndsWithoutDroppingItsOffset() = runTest {
        val old = open()
        old.move(1440)
        old.gone()
        session.onRendererReleased(old) { null }
        session.endAgentRun("run")
        session.watch()
        val fresh = attach("RETURNED")
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf(url), fresh.loads)
        assertEquals(1440, fresh.lastOffset)
        assertTrue(session.state.value.pageReady)
    }

    @Test fun aDifferentChatCannotAdoptAnIdleRestart() = runTest {
        val old = open()
        session.endAgentRun("run")
        old.gone()
        session.onRendererReleased(old) { null }
        session.beginAgentRun("different", "second")
        tools = BrowserTools(session, app, null, null, "second")
        assertTrue(tool("browser_read").has("error"))
        assertFalse(session.state.value.rendererVisible)
        assertEquals(listOf(url), old.loads)
    }

    @Test fun theFirstReadWaitsBrieflyForNewDomWithoutReloadingAgain() = runTest {
        val old = open()
        old.gone(crash = true)
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("HYDRATED", initialBlank = true)
        testScheduler.advanceTimeBy(100)
        assertEquals(1, fresh.readCount)
        fresh.hydrating = false
        testScheduler.advanceTimeBy(2_000)
        val result = read.await()
        assertTrue(result.toString(), result.optString("text").contains("HYDRATED"))
        assertEquals(listOf(url), fresh.loads)
        assertEquals(2, fresh.readCount)
    }

    @Test fun hidingABackgroundTabBeforeDetachDoesNotDiscardItsSafeLocation() = runTest {
        val old = open()
        session.watch()
        session.endAgentRun("run")
        session.onAppBackground()
        old.gone()
        session.close()
        session.onRendererReleased(old) { null }
        session.onAppForeground()
        assertFalse(session.state.value.rendererVisible)
        session.beginAgentRun("chat", "next")
        tools = BrowserTools(session, app, null, null, "next")
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("RETURNED")
        val result = read.await()
        assertTrue(result.toString(), result.optString("text").contains("RETURNED"))
        assertEquals(listOf(url), fresh.loads)
        assertFalse(session.state.value.visible)
    }

    @Test fun lossDoesNotTerminateAnotherViewsProcess() = runTest {
        val sibling = Any()
        val process = Any()
        var current = sibling
        val terminated = mutableListOf<Any>()
        session.rendererTerminateSupported = { true }
        session.renderProcessHandleProvider = { current to { terminated.add(it) } }
        val previous = attach("SIBLING")
        current = process
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        assertTrue("Only the callback's dead view was due for cleanup", terminated.isEmpty())
        previous.gone()
        session.onRendererReleased(previous) { null }
        assertTrue(terminated.isEmpty())
    }

    @Test fun takeoverDuringHydrationDoesNotReadAgainEvenAfterHandBack() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("NOT_MINE", initialBlank = true)
        testScheduler.advanceTimeBy(100)
        session.takeControl()
        session.handBack()
        fresh.hydrating = false
        testScheduler.advanceTimeBy(2_000)
        assertTrue(read.await().has("error"))
        assertEquals(1, fresh.readCount)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun blankReplacementIsBoundedAndNeverMasqueradesAsSuccess() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("NOT_READY", initialBlank = true)
        testScheduler.advanceTimeBy(2_000)
        assertEquals("browser_empty", read.await().optString("error"))
        assertEquals(2, fresh.readCount)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun repeatedLossLeavesEvidenceWithoutThePageAddress() = runTest {
        var page = open()
        session.watch()
        ShadowLog.clear()
        repeat(2) {
            page.gone()
            session.onRendererReleased(page) { null }
            page = attach("ATTEMPT_$it")
            testScheduler.advanceTimeBy(100)
        }
        page.gone(crash = true)
        session.onRendererReleased(page) { null }
        assertTrue(session.state.value.errorRetry)
        val evidence = ShadowLog.getLogsForTag("BrowserHost").map { it.msg }.filter { "recovery=" in it }
        assertTrue(evidence.toString(), evidence.any { "recovery=limit" in it && "cause=crash" in it })
        assertTrue(evidence.none { "fixture.invalid" in it || "scriptVersion" in it })
    }

    @Test fun visibleKillRestoresPositionAndASecondCrashWithoutClosing() = runTest {
        val old = open()
        session.watch()
        val window = session.state.value.activeWindowId
        old.move(1812)
        old.gone()
        session.onRendererReleased(old) { null }
        assertTrue("Visible tab never requested another WebView", session.state.value.rendererVisible)
        val next = attach("NEXT_STEP")
        testScheduler.advanceTimeBy(50)
        assertEquals(listOf(url), next.loads)
        assertEquals(1812, next.lastOffset)
        assertEquals(window, session.state.value.activeWindowId)
        assertTrue(session.state.value.agentVisualActive)
        assertTrue(tool("browser_read").optString("text").contains("NEXT_STEP"))
        next.move(2951)
        next.gone(crash = true)
        session.onRendererReleased(next) { null }
        val third = attach("CURRENT_STEP")
        testScheduler.advanceTimeBy(50)
        assertEquals(listOf(url), third.loads)
        assertEquals(2951, third.lastOffset)
        old.gone()
        assertTrue(tool("browser_read").optString("text").contains("CURRENT_STEP"))
        assertEquals(1, old.loads.size)
    }

    @Test fun hiddenReadRecoversOnlyWhenNeededAndNeverReturnsOldCachedLogs() = runTest {
        val old = open()
        assertTrue(tool("browser_read").optString("text").contains("OLD_STEP"))
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("CURRENT_STEP")
        val result = read.await()
        assertTrue(result.toString(), result.optString("text").contains("CURRENT_STEP"))
        assertEquals(listOf(url), fresh.loads)
        assertEquals(1, old.readCount)
        assertEquals(1, fresh.readCount)
        assertFalse(session.state.value.visible)
    }

    @Test fun finderInterruptedInFlightGetsOneFreshReadNotASecondToolCall() = runTest {
        val old = open().apply { crashDuringRead = true }
        val search = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_find", """{"text":"CURRENT_STEP"}""") }
        assertTrue(session.state.value.teardownRequested)
        session.onRendererReleased(old) { null }
        testScheduler.advanceTimeBy(100)
        val fresh = attach("CURRENT_STEP")
        val result = search.await()
        assertTrue(result.toString(), result.optJSONArray("hits")?.length() == 1)
        assertEquals(1, old.readCount)
        assertEquals(1, fresh.readCount)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun redirectedRecoveryDoesNotReadOrScrollTheOtherPage() = runTest {
        val old = open()
        old.move(877)
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val redirected = attach("DO_NOT_READ", "https://other.invalid/login")
        assertTrue(read.await().has("error"))
        assertEquals(listOf(url), redirected.loads)
        assertEquals(0, redirected.readCount)
        assertEquals(0, redirected.lastOffset)
    }

    @Test fun endingTheRunWhileWaitingForTheNewViewNeverLoadsOrReadsTheOldUrl() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        session.endAgentRun()
        session.beginAgentRun("chat", "different")
        val stale = attach("DO_NOT_READ")
        assertTrue(read.await().has("error"))
        assertEquals(0, stale.readCount)
        assertTrue(stale.loads.isEmpty())
    }

    @Test fun explicitCloseCancelsTheRestartAndFreshOpenWorksOnce() = runTest {
        val old = open()
        session.watch()
        old.gone()
        session.endSession()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        session.userOpen()
        val fresh = attach("NEW")
        testScheduler.advanceTimeBy(50)
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun dispatchedScriptIsNeverRemotelyReplayed() = runTest {
        val old = open()
        val error = runCatching { session.eval("window.SIDE_EFFECT = true") }.exceptionOrNull()
        assertEquals("browser_renderer_died", (error as? BrowserFailure)?.code)
        session.onRendererReleased(old) { null }
        assertTrue(tool("browser_read").has("error"))
        assertFalse(session.state.value.rendererVisible)
        assertEquals(1, old.interruptedActions)
        assertEquals(listOf(url), old.loads)
    }

    @Test fun anotherLossDuringRestartDoesNotLaunchMoreAttempts() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("NOT_READY", dieLoading = true)
        assertEquals("browser_renderer_died", read.await().optString("error"))
        assertEquals(listOf(url), fresh.loads)
        session.onRendererReleased(fresh) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(session.state.value.errorRetry)
    }

    @Test fun aManualRetryAfterTheCrashLimitReloadsExactlyOnceAtTheLastPosition() = runTest {
        var current = open()
        session.watch()
        repeat(2) {
            current.gone()
            session.onRendererReleased(current) { null }
            current = attach("ATTEMPT_$it")
            testScheduler.advanceTimeBy(50)
            assertEquals(listOf(url), current.loads)
        }
        current.move(1777)
        current.gone()
        session.onRendererReleased(current) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(session.state.value.errorRetry)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { session.openVisual(url, userInitiated = true) }
        val fresh = attach("RELOADED")
        assertEquals(url, retry.await().url)
        assertEquals(listOf(url), fresh.loads)
        assertEquals(1777, fresh.lastOffset)
    }

    @Test fun aTransientBlankGetsTimeToPaintAndAPersistentBlankOffersRetryWithoutPollingForever() = runTest {
        val old = open()
        session.watch()
        var captures = 0
        session.paintJsEvaluator = { _, script -> if ("innerText.length" in script) "5000" else "null" }
        session.paintCapture = {
            val file = File(app.cacheDir, "blank-${++captures}.png")
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.WHITE)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            BrowserShot(file.absolutePath, 64, 64)
        }
        testScheduler.advanceTimeBy(1_700)
        assertEquals(1, captures)
        assertFalse("A single blank frame caused a reload", session.state.value.teardownRequested)
        testScheduler.advanceTimeBy(1_500)
        assertTrue(session.state.value.teardownRequested)
        session.onRendererReleased(old) { null }
        val next = attach("STILL_BLANK")
        testScheduler.advanceTimeBy(12_000)
        assertEquals(listOf(url), next.loads)
        assertFalse(session.state.value.teardownRequested)
        assertEquals(PAINT_WATCHDOG_ERROR, session.state.value.error)
        assertTrue(session.state.value.errorRetry)
        val sampled = captures
        testScheduler.advanceTimeBy(12_000)
        assertEquals("Watchdog kept taking screenshots", sampled, captures)
    }

    @Test fun tryAgainOnABlankLiveViewCannotNoOpOnTheSameUrl() = runTest {
        val old = open()
        session.watch()
        old.move(700)
        session.showError(BrowserFailure("paint", PAINT_WATCHDOG_ERROR))
        val retry = async(start = CoroutineStart.UNDISPATCHED) { session.openVisual(url, userInitiated = true) }
        assertTrue(session.state.value.teardownRequested)
        session.onRendererReleased(old) { null }
        testScheduler.advanceTimeBy(100)
        val fresh = attach("NEW")
        assertEquals(url, retry.await().url)
        assertEquals(listOf(url), fresh.loads)
        assertEquals(700, fresh.lastOffset)
    }

    @Test fun aStandaloneHumanGetFormIsNotAutomaticallySubmittedAgain() = runTest {
        val old = attach("EDITED")
        session.openVisual(url, userInitiated = true)
        assertFalse(session.state.value.agentVisualActive)
        old.tapPage()
        old.webViewClient.onPageStarted(old, url, null)
        old.mainRequest(url)
        old.webViewClient.onPageFinished(old, url)
        old.gone()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        assertEquals(listOf(url), old.loads)
        assertTrue(session.state.value.errorRetry)
    }

    @Test fun aHumanEditedPageIsNotRecoveredOrReadBehindThem() = runTest {
        val old = open()
        session.watch()
        session.takeControl()
        old.tapPage()
        // A native page gesture can launch a GET-form submission. It isn't an app-issued reload.
        old.webViewClient.onPageStarted(old, url, null)
        old.mainRequest(url)
        old.webViewClient.onPageFinished(old, url)
        old.gone()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        assertEquals(BrowserDriving.User, session.state.value.driving)
        val blocked = tool("browser_read")
        assertEquals("browser_user_driving", blocked.optString("state"))
        assertFalse(blocked.has("text"))
        assertEquals(0, old.readCount)
    }

    @Test fun takingControlAndHandingBackDoesNotRenewAnOldRead() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        session.takeControl()
        session.handBack()
        val stale = attach("DO_NOT_READ")
        assertTrue(read.await().has("error"))
        assertTrue(stale.loads.isEmpty())
        assertEquals(0, stale.readCount)
    }

    @Test fun noAutomaticLoginOrCredentialNavigation() = runTest {
        val page = open("https://fixture.invalid/oauth/callback?code=one-time")
        session.watch()
        page.gone()
        session.onRendererReleased(page) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(tool("browser_read").has("error"))
        assertEquals(1, page.loads.size)
    }

    @Test fun aPostResponseIsNotAutomaticallyRequestedAsAGet() = runTest {
        val page = open()
        session.watch()
        page.webViewClient.shouldInterceptRequest(page, object : WebResourceRequest {
            override fun getUrl() = Uri.parse(this@BrowserRecoveryJiTTest.url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = true
            override fun getMethod() = "POST"
            override fun getRequestHeaders() = emptyMap<String, String>()
        })
        page.gone()
        session.onRendererReleased(page) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(tool("browser_read").has("error"))
        assertEquals(1, page.loads.size)
    }

    @Test fun pressureRefusesRestoreUntilMemoryIsAvailableWithoutDiscardingThePage() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val manager = Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)!!)
        manager.setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 490L shl 20 })
        assertEquals("browser_renderer_blocked", tool("browser_read").optString("error"))
        assertFalse(session.state.value.rendererVisible)
        manager.setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 1024L shl 20 })
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("AFTER_PRESSURE")
        assertTrue(read.await().optString("text").contains("AFTER_PRESSURE"))
        assertEquals(listOf(url), fresh.loads)
    }

    @Test fun aStaleToolCannotConsumeTheCurrentRunsRecovery() = runTest {
        val old = open()
        old.gone()
        session.onRendererReleased(old) { null }
        val stale = BrowserTools(session, app, null, null, "prior")
        val call = AgentToolCall("old", "browser_read", "{}")
        assertTrue(stale.prepare(call)!!.execute().error)
        assertFalse(session.state.value.rendererVisible)
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("CORRECT_RUN")
        assertTrue(read.await().optString("text").contains("CORRECT_RUN"))
        assertEquals(1, fresh.readCount)
    }

    @Test fun anUncommittedNavigationDoesNotResurrectThePreviousPage() = runTest {
        val old = open()
        session.watch()
        old.webViewClient.onPageStarted(old, "https://fixture.invalid/next", null)
        old.gone()
        session.onRendererReleased(old) { null }
        assertFalse(session.state.value.rendererVisible)
        assertTrue(tool("browser_read").has("error"))
    }

    @Test fun aFreshModelReadCanRecoverAnExistingManualTabAfterItIsHidden() = runTest {
        val old = attach("READING")
        session.openVisual(url, userInitiated = true)
        session.close()
        assertTrue(tool("browser_read").optString("text").contains("READING"))
        old.gone()
        session.onRendererReleased(old) { null }
        val read = async(start = CoroutineStart.UNDISPATCHED) { tool("browser_read") }
        val fresh = attach("FRESH")
        assertTrue(read.await().optString("text").contains("FRESH"))
        assertEquals(listOf(url), fresh.loads)
        assertFalse(session.state.value.visible)
    }
}

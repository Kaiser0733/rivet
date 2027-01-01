package com.kaiser.rivet.browser

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.view.PixelCopy
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.kaiser.rivet.ui.browser.BrowserTabs
import com.kaiser.rivet.ui.browser.BrowserWindowInfo
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.app.DownloadManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import com.kaiser.rivet.local.LocalModelManager
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.actionMayHaveActed
import com.kaiser.rivet.agent.actionDispatchContext
import com.kaiser.rivet.agent.actionIsCurrent
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class BrowserMode { Reader, Renderer }

data class BrowserWindowSummary(
    val id: String,
    val title: String,
    val url: String,
    val fidelity: BrowserFidelity,
    val active: Boolean,
    val thumbnailFile: String? = null,
    val favicon: android.graphics.Bitmap? = null,
)

private data class BrowserRunProgress(
    val marker: Long,
    val activeTools: Int = 0,
    val heldWindow: String? = null,
    val readUrl: String? = null,
    val readChunk: Int? = null,
)

data class BrowserDownloadPrompt(
    val url: String,
    val fileName: String,
    val sizeBytes: Long,
    val metered: Boolean,
)

internal const val PAINT_WATCHDOG_ERROR =
    "The page is still blank. Try again when it finishes loading."

internal fun shouldClearPaintError(
    state: BrowserUiState,
    sampledUrl: String,
    verdict: PaintVerdict,
): Boolean = verdict == PaintVerdict.Painted && state.error == PAINT_WATCHDOG_ERROR &&
    state.url == sampledUrl

class BrowserChatPage internal constructor(
    val url: String,
    val title: String = "",
    val excerpt: String = "",
)

data class BrowserUiState(
    /** The full-screen visual browser is on screen. */
    val visible: Boolean = false,
    val url: String = "",
    val title: String = "",
    val mode: BrowserMode = BrowserMode.Reader,
    val readerText: String = "",
    val chunkIndex: Int = 0,
    val chunkCount: Int = 0,
    val chunkAnchor: String = "",
    val needsRenderer: Boolean = false,
    val rendererVisible: Boolean = false,
    val teardownRequested: Boolean = false,
    val pageReady: Boolean = false,
    val readerMode: Boolean = false,
    val watchVisible: Boolean = false,
    val watchSessionId: String? = null,
    val chatPage: BrowserChatPage? = null,
    val chatBrowserWorking: Boolean = false,
    val chatBrowserError: String? = null,
    val chatBrowserRetryUrl: String? = null,
    val rendererGeneration: Long = 0,
    val visualScreenshot: String? = null,
    val tier: BrowserTier = BrowserTier.Normal,
    val capMb: Int = 0,
    val modelLoaded: Boolean = false,
    val budgetLine: String = "",
    val domains: List<BrowserVisit> = emptyList(),
    val windows: List<BrowserWindowSummary> = emptyList(),
    val activeWindowId: String? = null,
    val agentRunActive: Boolean = false,
    val agentRendererUse: Boolean = false,
    val downloadPrompt: BrowserDownloadPrompt? = null,
    val notice: String? = null,
    val budgetCloseAction: Boolean = false,
    val error: String? = null,
    val errorRetry: Boolean = false,
    val loadValveNotice: String? = null,
    val fullPage: Boolean = false,
    val allowJs: Boolean = true,
    val blockThirdParty: Boolean = true,
    val desktopMode: Boolean = false,
    val fidelity: BrowserFidelity? = null,
    val modal: BrowserModalState? = null,
) {
    internal fun chatPreviewVisible(chatId: String?): Boolean =
        chatPage != null && chatId != null && watchSessionId == chatId && !visible

    val agentVisualActive: Boolean
        get() = BrowserVisualPolicy.visualActive(
            agentRunActive, agentRendererUse, rendererVisible && !teardownRequested)
}

data class BrowserOpenResult(
    val url: String,
    val title: String,
    val chunks: Int,
    val needsRenderer: Boolean,
    val tier: BrowserTier,
    val capMb: Int,
    val httpStatus: Int? = null,
    val httpWarning: String? = null,
    val nodeCount: Int = 0,
    val hasCanvas: Boolean = false,
    val jsEnabled: Boolean = true,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val surface: BrowserSurface = BrowserSurface.Text,
    val text: String? = null,
    val devicePixelRatio: Double = 0.0,
    val cssViewportWidth: Int = 0,
    val cssViewportHeight: Int = 0,
    val staleModuleWarning: String? = null,
    val staleModules: List<String> = emptyList(),
    val hardReloaded: Boolean = false,
    val contentType: String? = null,
    val pdf: Boolean = false,
    val pdfBytes: Long? = null,
    val note: String? = null,
    val searchFallbackFrom: String? = null,
)

data class BrowserEvalResult(val content: String, val origin: String)

enum class BrowserKeyAction { Press, Down, Up }

enum class BrowserModalKind { Alert, Confirm, Prompt }

data class BrowserModalState(val kind: BrowserModalKind, val message: String)

data class BrowserKeyTarget(
    val found: Boolean,
    val sensitive: Boolean,
    val risky: Boolean,
    val description: String,
)

data class BrowserStatusResult(
    val alive: Boolean,
    val healthy: Boolean,
    val mode: String,
    val url: String,
    val title: String,
    val tier: BrowserTier,
    val capMb: Int,
    val loopbackExempt: Boolean,
    val tierAllows: String,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val pageReady: Boolean,
    val allowJs: Boolean,
    val jsErrors: Int,
    val lastError: String?,
    val hint: String? = null,
    val modal: BrowserModalState? = null,
    val systemAvailableMiB: Long? = null,
    val ownPssMiB: Long? = null,
    val pressureEstimateMiB: Int = 0,
    val devicePixelRatio: Double = 0.0,
    val cssViewportWidth: Int = 0,
    val cssViewportHeight: Int = 0,
    val documentHidden: Boolean? = null,
    val visibilityState: String? = null,
    val frameCount: Int? = null,
    val lastFrameMs: Long? = null,
    val sinceLastFrameMs: Long? = null,
    val frozen: Boolean = false,
    val shader: BrowserShaderDiagnostics = BrowserShaderDiagnostics(),
    val rendererAlive: Boolean = alive,
    val readerReady: Boolean = false,
    val readerCapable: Boolean = false,
    val viewportSource: String = "none",
)

data class BrowserResetResult(
    val reset: Boolean,
    val rendererKilled: Boolean,
    val storageCleared: Boolean,
    val reopened: Boolean,
    val previousUrl: String,
    val url: String,
    val title: String,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val tier: BrowserTier,
    val alive: Boolean,
    val detail: String? = null,
)

data class BrowserWaitResult(
    val matched: Boolean,
    val elapsedMs: Long,
    val url: String,
    val title: String,
    val condition: String,
)

data class BrowserKeyResult(
    val key: String,
    val modifiers: List<String>,
    val action: String,
    val dispatched: String,
    val url: String,
    val changed: String,
    val target: String,
)

data class BrowserConsoleSnapshot(
    val result: BrowserConsoleQueryResult,
    val rendererAlive: Boolean,
    val url: String,
    val shader: BrowserShaderDiagnostics = BrowserShaderDiagnostics(),
    val page: Long = 0,
)

data class BrowserReadResult(
    val url: String,
    val title: String,
    val chunk: Int,
    val total: Int,
    val anchor: String,
    val text: String,
    val isLast: Boolean,
    val refs: List<BrowserElementRef> = emptyList(),
)


private const val HEADLESS_ATTACH_GRACE_MS = 500L
private const val LOAD_VALVE_NOTICE =
    "The phone cannot handle this project's load; the browser renderer was stopped."

private data class FrameStepOutcome(val requested: Int, val rendered: Int, val completed: Boolean)

// A visible canvas can be painting a dark WebGL scene that a pixel sample cannot
// read reliably, especially when the software draw fallback is used.
private const val PAINT_CANVAS_SCRIPT = """(function(){
  var canvases = document.querySelectorAll('canvas');
  for (var i = 0; i < canvases.length; i++) {
    var r = canvases[i].getBoundingClientRect();
    if (r.width > 1 && r.height > 1) return 'true';
  }
  return 'false';
})()"""

/**
 * Session-scoped browser state and agent backend. The host attaches a WebView; a headless
 * one starts only when no host arrives.
 */
class BrowserSession(
    internal val app: Application,
    private val models: LocalModelManager?,
) : ComponentCallbacks2 {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val backend = BrowserRuntime.router(app)
    private val actionLock = BrowserActionLock(backend)
    private val uploads = BrowserUploads(SystemClock::elapsedRealtime)
    internal var userFilePicker: ((UploadInput, (Array<Uri>?) -> Unit) -> Boolean)? = null
    private val prefs = app.getSharedPreferences("browser", Context.MODE_PRIVATE)
    private val memorySettings = BrowserMemorySettings(app)
    private var sessionMemoryLimit: BrowserMemoryLimit? = null
    private val readerService = ReaderService()
    private val readerCache = ReaderCache()
    private val consoleBuffer = BrowserConsoleBuffer()
    private val shaderTracker = BrowserShaderTracker()
    private val trail = BrowserDomainTrail()
    private var snapshots = BrowserSnapshotStore(File(app.filesDir, "browser-snapshots"))
    private var shotStore = BrowserShotStore(app.filesDir, "unbound")
    var projectKey: String = "unbound"
        set(value) {
            field = value.ifBlank { "unbound" }
            shotStore = BrowserShotStore(app.filesDir, field)
        }
    private val windows = linkedMapOf<String, BrowserSnapshot>().apply {
        snapshots.loadAll().forEach { put(it.id, it) }
    }
    private val tabIcons = mutableMapOf<String, Pair<String, android.graphics.Bitmap>>()
    private var activeWindowId: String? = null
    private var textPage: ReaderPage? = null
    private var readerSampleJob: kotlinx.coroutines.Job? = null
    private val paintWatchdog = PaintWatchdog()
    private val hangValve = BrowserHangValve()
    private val hangRequests = java.util.concurrent.atomic.AtomicLong()
    private var hangArmed = false
    private var hangCallback: Choreographer.FrameCallback? = null
    private var paintWatchdogJob: kotlinx.coroutines.Job? = null
    @Volatile private var pendingRestart: RendererRestart? = null
    private val recoveryEpoch = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var unsafeNavigation = false
    private val humanInput = java.util.concurrent.atomic.AtomicLong()
    private var humanEditedPage = false
    @Volatile private var requestedGet: ObservedMainGet? = null
    @Volatile private var mainGet: ObservedMainGet? = null
    private val restartLimit = RendererRestartLimit()
    private var restoredNavigation: Long? = null
    private var goneRenderer: WebView? = null
    private var viewportY: Int? = null
    private var pageLoading: Boolean = false
    private var startedLocation: String? = null
    private var commitProbe: Job? = null
    @Volatile private var pendingMainFrameError: BrowserFailure? = null
    private var lastMainHttpStatus: Int? = null
    private var lastHttpWarning: String? = null
    private var activeUrl: String = ""
    private var activeTitle: String = ""
    @Volatile private var renderer: WebView? = null
    private val liveRenderer get() = renderer?.takeUnless { it === goneRenderer || _state.value.teardownRequested }
    private var headlessRenderer: WebView? = null
    private var headlessAttachJob: Job? = null
    private var headlessReleaseJob: Job? = null
    private var tabLoadJob: Job? = null
    internal var headlessRendererFactory: (Context) -> WebView = { context -> BrowserWebView(context) }
    /** The view the session last tore down, so a caller can tell "released" from "never mine". */
    private var releasedRenderer: java.lang.ref.WeakReference<WebView>? = null
    private var pendingModal: PendingModal? = null
    private var teardown = RendererTeardown()
    private val processRegistry = RendererProcessRegistry()
    internal var rendererTerminateSupported: () -> Boolean = {
        runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_TERMINATE)
        }.getOrDefault(false)
    }
    internal var renderProcessHandleProvider: (WebView) -> Pair<Any, (Any) -> Boolean>? = { view ->
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.GET_WEB_VIEW_RENDERER) }.getOrDefault(false)) {
            WebViewCompat.getWebViewRenderProcess(view)?.let { process ->
                process to { target -> (target as androidx.webkit.WebViewRenderProcess).terminate() }
            }
        } else null
    }
    private var rendererFailure: BrowserFailure? = null
    private var rendererStartFailure: BrowserFailure? = null
    private val unreportedDeath = java.util.concurrent.atomic.AtomicReference<BrowserFailure?>()
    private var rendererEnded = CompletableDeferred<BrowserFailure>()
    private var rendererReady: CompletableDeferred<WebView>? = null
    private var pageFinished: CompletableDeferred<Unit>? = null
    private var budget = BrowserGovernor.decide(BrowserMemorySignals(0))
    private var lastRendererStart = 0L
    private var lastActivityAt = 0L
    internal var memoryProbe = BrowserMemoryProbe(rendererPss = { sampleRendererPss() })
    private var baselineOwnPss = 0L
    private var baselineAvailMem = 0L
    private var lastOwnGrowthBytes = 0L
    private var observedBrowserBytes = 0L
    @Volatile private var readerDirty = true
    private var elementRefs: List<BrowserElementRef> = emptyList()
    private var historyView: WebView? = null
    private var resetNativeHistoryOnFinish = false
    private var pendingSnapshotRestore: Pair<String, BrowserSnapshot>? = null
    private var idleJob: kotlinx.coroutines.Job? = null
    private val idleArming = BrowserIdleArming()
    private var appBackgrounded = false
    private var releasingView: WebView? = null
    private val destroyedViews = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private var pendingGoneView: WebView? = null
    private var pendingGoneJob: kotlinx.coroutines.Job? = null
    private var periodic: kotlinx.coroutines.Job? = null
    private var baselineJob: kotlinx.coroutines.Job? = null
    private var postLoadBudgetJob: kotlinx.coroutines.Job? = null
    private var teardownWatchdog: kotlinx.coroutines.Job? = null
    private var forceDestroyed: WebView? = null
    private var paintRecoveryJob: kotlinx.coroutines.Job? = null
    private var restartJob: Job? = null
    private val rotationScroll = ScrollRestore()
    private var scrollLayoutListener: android.view.View.OnLayoutChangeListener? = null
    private var lastPaintedFrame: NavigationFrame? = null
    private var pageGeneration = 0L
    private var lastPageProbe: BrowserPageProbe? = null
    internal var shotSaver: (suspend (String, ByteArray) -> String)? = null
    internal var frameStepTimeoutMs: Long = 4_000L
    internal var canvasCaptureTimeoutMs: Long = 900L

    private val _state = MutableStateFlow(BrowserUiState(
        allowJs = prefs.getBoolean("allow_js", true),
        // Stock Chrome accepts third-party cookies; blocking them breaks embedded sign-in/challenge frames.
        blockThirdParty = prefs.getBoolean("block_third_party", false),
        desktopMode = prefs.getBoolean("desktop", BrowserDesktopMode.DEFAULT_DESKTOP),
    ))
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    var bookmarkWriter: (suspend (String, String) -> String?)? = null
    var previewStarter: (suspend (String, String) -> String?)? = null
    var customTabOpener: ((String) -> Boolean)? = null

    /**
     * Test support: stops the transient jobs that attach/onPageFinished start and
     * waits for them to finish. A test replaces Dispatchers.Main between cases, and
     * a coroutine still handing back from Dispatchers.Default would read Main while
     * that replacement is in progress, which kotlinx-coroutines-test rejects.
     */
    internal suspend fun awaitPendingWorkForTest() {
        val pending = listOfNotNull(
            baselineJob, periodic, postLoadBudgetJob, teardownWatchdog,
            idleJob, readerSampleJob, paintRecoveryJob, paintWatchdogJob, pendingGoneJob, restartJob, commitProbe,
            headlessAttachJob, headlessReleaseJob, tabLoadJob,
        )
        pending.forEach { it.cancel() }
        pending.forEach { it.join() }
    }

    init {
        runCatching { WebView.setWebContentsDebuggingEnabled(false) }
        app.registerComponentCallbacks(this)
        refreshBudget()
        models?.loadedId?.let { loaded -> scope.launch { loaded.collect { refreshBudget() } } }
        models?.modelFootprintBytes?.let { footprint ->
            scope.launch { footprint.collect { refreshBudget() } }
        }
    }

    fun beginAgentRun(sessionId: String? = null) = beginAgentRun(sessionId, UUID.randomUUID().toString())

    @Synchronized fun beginAgentRun(sessionId: String?, runId: String) {
        if (!backend.current.value.builtIn) return
        uploads.bind(runId)
        replaceBrowserRun(BrowserRunProgress(nextRunMarker.incrementAndGet()))
        _state.update { it.copy(agentRunActive = true,
            watchVisible = it.watchVisible && it.watchSessionId == sessionId, watchSessionId = sessionId,
            chatPage = if (it.watchSessionId == sessionId) it.chatPage else null,
            chatBrowserError = if (it.watchSessionId == sessionId) it.chatBrowserError else null,
            chatBrowserRetryUrl = if (it.watchSessionId == sessionId) it.chatBrowserRetryUrl else null,
            chatBrowserWorking = false) }
    }

    internal fun dismissChatPreview() {
        _state.update { it.copy(watchVisible = false, chatPage = null, chatBrowserWorking = false) }
    }

    private fun markChatBrowserWork(page: BrowserChatPage? = null) {
        _state.update {
            val target = page ?: it.chatPage
            if (!it.agentRunActive || it.watchSessionId == null || target == null) it
            else it.copy(chatPage = target, chatBrowserWorking = true,
                chatBrowserError = if (page != null) null else it.chatBrowserError,
                chatBrowserRetryUrl = if (page != null) null else it.chatBrowserRetryUrl)
        }
    }

    @Synchronized internal fun finishChatBrowserWork(
        runId: String?,
        reason: String? = null,
        keepError: Boolean = false,
        retryUrl: String? = null,
        keepRetry: Boolean = false,
    ) {
        if (runId != null && !uploads.owns(runId)) return
        _state.update { state ->
            if (!state.agentRunActive || state.watchSessionId == null) state
            else state.copy(chatBrowserWorking = false,
                chatBrowserError = if (keepError) state.chatBrowserError else reason,
                chatBrowserRetryUrl = when {
                    keepError || keepRetry -> state.chatBrowserRetryUrl
                    retryUrl != null -> retryUrl
                    else -> null
                },
                chatPage = state.chatPage ?: reason?.let {
                    BrowserChatPage(retryUrl ?: state.url, state.title)
                })
        }
    }

    @Synchronized fun endAgentRun(runId: String) {
        if (uploads.owns(runId)) endAgentRun()
    }

    @Synchronized fun endAgentRun() {
        uploads.bind(null)
        replaceBrowserRun(null)
        _state.update { it.copy(agentRunActive = false, agentRendererUse = false,
            chatBrowserWorking = false) }
    }

    private val nextRunMarker = java.util.concurrent.atomic.AtomicLong()
    private val runProgress = MutableStateFlow<BrowserRunProgress?>(null)

    private fun replaceBrowserRun(next: BrowserRunProgress?) {
        val old = runProgress.value
        runProgress.value = next
        if (old != null && (old.heldWindow != null || old.activeTools > 0)) resumeIdleIfHidden()
    }

    // Every chat turn binds a run. Only actual page work suspends the idle deadline.
    @Synchronized internal fun beginBrowserTool(runId: String?): Long? {
        if (runId == null || !uploads.owns(runId)) return null
        val marker = runProgress.value?.marker ?: return null
        runProgress.update { it?.copy(activeTools = it.activeTools + 1) }
        return marker
    }

    @Synchronized internal fun finishBrowserTool(marker: Long?, success: Boolean) {
        if (marker == null || runProgress.value?.marker != marker) return
        val state = _state.value
        val held = if (success && state.rendererVisible && !state.teardownRequested &&
            state.mode == BrowserMode.Renderer && textPage == null) state.activeWindowId else null
        runProgress.update { it?.copy(activeTools = it.activeTools - 1, heldWindow = held ?: it.heldWindow) }
        if (!holdsBrowser()) resumeIdleIfHidden(keepDeadline = true)
    }

    private fun holdsBrowser(): Boolean {
        val run = runProgress.value ?: return false
        return run.activeTools > 0 || (run.heldWindow != null && run.heldWindow == _state.value.activeWindowId)
    }

    private fun resumeIdleIfHidden(keepDeadline: Boolean = false) {
        val window = _state.value.activeWindowId
        scope.launch {
            val state = _state.value
            if (window != state.activeWindowId || (keepDeadline && idleArming.armed)) return@launch
            if ((pendingRestart != null || state.rendererVisible && !state.teardownRequested) &&
                !holdsBrowser() && BrowserIdleTimer.shouldEndOnTimer(state.visible, appBackgrounded)) armIdle()
        }
    }

    @Synchronized private fun retireBrowserUse() {
        runProgress.update { if (it == null) null else BrowserRunProgress(nextRunMarker.incrementAndGet()) }
        cancelIdle()
    }

    private fun cancelIdle() {
        idleJob?.cancel()
        idleJob = null
        idleArming.onActivity()
    }

    /** Human open: always the full-screen visual browser, never the reader face. */
    fun userOpen() = userOpen(activeUrl.ifBlank { _state.value.url })

    private fun userOpen(target: String) {
        if (!backend.current.value.builtIn) return
        startMemoryBudget()
        idleJob?.cancel(); idleJob = null
        idleArming.onActivity()
        lastActivityAt = System.currentTimeMillis()
        unparkRenderer()
        _state.update { it.copy(visible = true, readerMode = false, error = null) }
        if (target == activeUrl && currentRestart() != null) {
            resumeVisibleRestart()
            return
        }
        if (rendererFailure?.code == "browser_renderer_died" && target == activeUrl) {
            rendererFailure?.let { failure ->
                _state.update { it.copy(error = browserNoticeCopy(failure.code, failure.message).text, errorRetry = true) }
            }
            return
        }
        if (!BrowserUrlPolicy.isBlankTab(target) &&
            (renderer == null || _state.value.teardownRequested || _state.value.url != target)) {
            scope.launch {
                runCatching { openVisual(target, userInitiated = true) }.onFailure { err ->
                    showError(err as? BrowserFailure
                        ?: BrowserFailure("browser_error", "The visual browser could not open."))
                }
            }
        }
    }

    fun show() = userOpen()

    /** Watch an existing AI visual session without reloading it. */
    fun watch() {
        if (!backend.current.value.builtIn) return
        idleJob?.cancel(); idleJob = null
        idleArming.onActivity()
        lastActivityAt = System.currentTimeMillis()
        if (renderer != null || _state.value.rendererVisible) {
            unparkRenderer()
            _state.update { it.copy(visible = true, readerMode = false) }
        } else userOpen()
    }

    internal fun openChatBrowser() {
        if (!backend.current.value.builtIn) return
        val current = _state.value
        val page = current.chatPage ?: return
        if (current.rendererVisible && !current.teardownRequested && current.url == page.url) {
            watch()
        } else if (page.url == activeUrl && !BrowserGovernor.canOpenRenderer(budget.tier, interaction = true)) {
            _state.update { it.copy(visible = true, url = page.url, title = page.title, error = null) }
            scope.launch {
                try { showReader() }
                catch (failure: BrowserFailure) { showError(failure) }
            }
        } else {
            userOpen(page.url)
        }
    }

    /** Closing the screen hides the chat card and lets the visual session idle-expire. */
    fun close() {
        val restart = pendingRestart
        if (restart != null && (!restart.restoring || restart.agentUse && _state.value.agentRunActive)) {
            paintRecoveryJob?.cancel()
            paintWatchdogJob?.cancel()
        } else pausePaintRecovery()
        unparkRenderer(verifyPaint = false)
        _state.update { it.copy(visible = false, readerMode = false, watchVisible = false,
            chatPage = null, chatBrowserWorking = false) }
        armIdle()
    }

    /** MainActivity.onStop: the same three-minute clock, not a second timer. */
    fun onAppBackground() {
        if (!backend.current.value.builtIn) return
        appBackgrounded = true
        if (holdsBrowser()) return cancelIdle()
        val now = System.currentTimeMillis()
        if (idleArming.onBackground(renderer != null || _state.value.rendererVisible || pendingRestart != null, now)) {
            val deadline = idleArming.deadline
            armIdle((deadline - now).coerceAtLeast(0L), deadline)
        }
    }

    /** MainActivity.onStart: enforce an expired deadline, or rearm a still-hidden browser. */
    fun onAppForeground() {
        if (!backend.current.value.builtIn) return
        appBackgrounded = false
        if (holdsBrowser()) {
            cancelIdle()
            resumeVisibleRestart()
            return
        }
        val now = System.currentTimeMillis()
        val visible = _state.value.visible
        val wasArmed = idleArming.armed
        val deadline = idleArming.deadline
        if (idleArming.onForeground(now)) {
            expireIdle()
            return
        }
        resumeVisibleRestart()
        if (BrowserIdleTimer.shouldRearmHiddenBrowser(visible, wasArmed, deadline, now)) {
            armIdle(remainingMs = deadline - now, deadline = deadline)
        } else {
            idleJob?.cancel()
            idleJob = null
        }
    }

    private fun armIdle(
        remainingMs: Long = BrowserIdleTimer.IDLE_MS,
        deadline: Long = System.currentTimeMillis() + remainingMs,
    ) {
        if (holdsBrowser()) return cancelIdle()
        idleJob?.cancel()
        idleArming.armUntil(deadline)
        idleJob = scope.launch {
            delay(remainingMs)
            if (BrowserIdleTimer.shouldEndOnTimer(_state.value.visible, appBackgrounded)) expireIdle()
        }
    }

    private fun expireIdle() {
        if (holdsBrowser()) return cancelIdle()
        android.util.Log.d("BrowserHost", "Session ended by idle deadline")
        endSession()
    }

    /** The visible Close control and browser_close: save, destroy, free, clear the card. */
    fun endSession() {
        uploads.invalidate(BrowserUploads.pageChanged())
        unreportedDeath.set(null)
        rendererStartFailure = null
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        headlessReleaseJob?.cancel()
        headlessReleaseJob = null
        tabLoadJob?.cancel()
        tabLoadJob = null
        textPage = null
        sessionMemoryLimit = null
        cancelRecovery()
        restartLimit.reset()
        paintWatchdog.reset()
        rotationScroll.clear()
        postLoadBudgetJob?.cancel()
        postLoadBudgetJob = null
        retireBrowserUse()
        readerSampleJob?.cancel()
        readerSampleJob = null
        val id = activeWindowId
        val current = id?.let { windows[it] }
        if (id != null && current != null) {
            snapshots.save(current.copy(title = activeTitle,
                lastUsedAt = System.currentTimeMillis()))
        }
        saveActiveSnapshot()
        readerDirty = true
        readerCache.invalidate()
        unparkRenderer()
        elementRefs = emptyList()
        pendingSnapshotRestore = null
        _state.update {
            it.copy(visible = false, readerMode = false,
                visualScreenshot = null, watchVisible = false, pageReady = false,
                chatPage = null, chatBrowserWorking = false,
                agentRendererUse = false, budgetCloseAction = false,
                downloadPrompt = null, loadValveNotice = null)
        }
        setHangValveArmed(false)
        resetPageDiagnostics()
        runCatching { CookieManager.getInstance().flush() }
        requestRendererTeardown()
        rendererFailure = null
        armTeardownWatchdog()
    }

    private fun cancelRecovery() {
        recoveryEpoch.incrementAndGet()
        pendingRestart?.finished?.complete(false)
        pendingRestart = null
        restartJob?.cancel()
        restartJob = null
    }

    internal fun dispose() {
        app.unregisterComponentCallbacks(this)
        bookmarkWriter = null
        endSession()
        scope.launch {
            teardownWatchdog?.join()
            pendingGoneJob?.join()
            headlessReleaseJob?.join()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    fun clearNotice() {
        _state.update { it.copy(notice = null, error = null, loadValveNotice = null) }
    }

    fun contextLine(): String {
        refreshBudget()
        val line = BrowserGovernor.contextLine(budget)
        val modes = " Browser text reads stay invisible; visual page is for the user."
        val valve = _state.value.loadValveNotice?.let { " $it" }.orEmpty()
        return "$line$modes$valve"
    }

    private fun startMemoryBudget() {
        if (sessionMemoryLimit == null) sessionMemoryLimit = memorySettings.limit()
    }

    fun refreshBudget(publish: Boolean = true, ownGrowthBytes: Long? = null) {
        if (ownGrowthBytes != null) lastOwnGrowthBytes = ownGrowthBytes.coerceAtLeast(0L)
        val manager = app.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        val loaded = models?.loadedId?.value != null
        val footprint = if (loaded) models?.modelFootprintBytes?.value ?: 0L else 0L
        val liveUrl = activeUrl.ifBlank { _state.value.url }
        val loopback = BrowserAuthGuard.isLoopback(liveUrl)
        if (loopback) {
            lastOwnGrowthBytes = 0L
            observedBrowserBytes = 0L
            budget = BrowserGovernor.decide(BrowserMemorySignals(info.availMem, footprint,
                observedBrowserBytes = 0L, loopbackLive = true))
            if (publish) {
                _state.update {
                    it.copy(tier = BrowserTier.Normal, capMb = 0, modelLoaded = budget.modelLoaded,
                        budgetLine = BrowserGovernor.contextLine(budget),
                        budgetCloseAction = false)
                }
            }
            setHangValveArmed(true)
            return
        }
        setHangValveArmed(false)
        if (baselineAvailMem > 0L) {
            observedBrowserBytes = BrowserObservedCost.bytes(
                lastOwnGrowthBytes, baselineAvailMem, info.availMem)
        } else if (ownGrowthBytes != null) {
            observedBrowserBytes = lastOwnGrowthBytes
        }
        val previousTier = budget.tier
        budget = BrowserGovernor.decide(BrowserMemorySignals(info.availMem, footprint,
            observedBrowserBytes = observedBrowserBytes), sessionMemoryLimit ?: memorySettings.limit())
        if (publish) {
            val visible = _state.value.visible
            val actions = if (_state.value.rendererVisible) {
                BrowserShedLadder.actions(previousTier, budget.tier, visible)
            } else emptyList()
            val announcements = mutableListOf<String>()
            actions.forEach { action ->
                when (action) {
                    BrowserShedAction.TightenDiet -> {
                        _state.update { it.copy(fullPage = false) }
                        // The new diet applies to future requests; reload can repeat a POST.
                        announcements += "diet tightened"
                    }
                    BrowserShedAction.UnloadFarthestWindow -> {
                        unloadInactiveWindows()
                        announcements += "an inactive window was unloaded"
                    }
                    BrowserShedAction.ReaderFirstMessage ->
                        announcements += "Browser is over its memory budget — switched to reader-first."
                    BrowserShedAction.ShowBudgetCloseAction ->
                        announcements += "Browser is over its memory budget — close the browser to free memory."
                    BrowserShedAction.DestroyHiddenRenderer -> Unit // Handled after publishing the new tier.
                }
            }
            var budgetAction = false
            if (budget.tier == BrowserTier.NoRenderer && _state.value.rendererVisible && visible) {
                budgetAction = true
                if (announcements.none { it.contains("close the browser") }) {
                    announcements += "Browser is over its memory budget — close the browser to free memory."
                }
            }
            if (budget.tier != BrowserTier.NoRenderer) budgetAction = false
            val prefix = "Estimated browser pressure: ${budget.observedMb} MiB."
            _state.update {
                it.copy(tier = budget.tier, capMb = budget.capMb, modelLoaded = budget.modelLoaded,
                    budgetLine = BrowserGovernor.contextLine(budget),
                    budgetCloseAction = budgetAction,
                    notice = if (announcements.isEmpty()) it.notice
                    else (listOf(prefix) + announcements).joinToString(" "))
            }
        }
        if (publish && !BrowserGovernor.canOpenRenderer(budget.tier, interaction = true) &&
            _state.value.rendererVisible && !_state.value.visible && !_state.value.teardownRequested) {
            val reason = BrowserGovernor.refusalReason(budget)
            failRenderer(BrowserFailure("browser_renderer_blocked",
                "$reason Inspect the page before repeating any action that may have reached it."))
        }
    }

    private fun sampleRendererPss(): Long? = runCatching {
        val manager = app.getSystemService(android.app.ActivityManager::class.java) ?: return null
        val ownPid = android.os.Process.myPid()
        val ownUid = android.os.Process.myUid()
        val candidates = manager.runningAppProcesses.orEmpty()
            .filter { it.uid == ownUid && it.pid != ownPid }
        if (candidates.isEmpty()) return null
        val memory = manager.getProcessMemoryInfo(candidates.map { it.pid }.toIntArray())
        val processes = candidates.mapIndexed { index, process ->
            RendererProcess(process.pid, process.uid,
                (memory.getOrNull(index)?.totalPss?.toLong() ?: 0L) * 1024L)
        }
        selectRendererPss(processes, ownPid, ownUid)
    }.getOrNull()

    private fun availableMemBytes(): Long? {
        val manager = app.getSystemService(android.app.ActivityManager::class.java) ?: return null
        val info = android.app.ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.availMem
    }

    private fun unloadInactiveWindows() {
        val active = activeWindowId
        val farthest = windows.filterKeys { it != active }
            .minByOrNull { it.value.lastUsedAt }?.key ?: return
        windows.remove(farthest)
        _state.update { it.copy(windows = windowSummaries()) }
    }

    internal suspend fun openForAgent(
        url: String,
        newWindow: Boolean,
        projectPreview: Boolean,
        mode: BrowserOpenMode = BrowserOpenMode.Auto,
        hardReload: Boolean = false,
    ): BrowserOpenResult {
        val page = BrowserChatPage(url)
        markChatBrowserWork(page)
        try {
            unreportedDeath.getAndSet(null)?.let { if (url == activeUrl) throw it }
            val result = when (mode.surface(url, projectPreview)) {
                BrowserSurface.Text -> openText(url, newWindow, projectPreview, sourceText = mode == BrowserOpenMode.Reader)
                BrowserSurface.Visual -> openVisual(url, userInitiated = false, newWindow = newWindow,
                    projectPreview = projectPreview, agentAction = true, hardReload = hardReload)
            }
            _state.update {
                if (it.chatPage !== page) it
                else it.copy(chatPage = BrowserChatPage(result.url, result.title, result.text.orEmpty().take(320)),
                    chatBrowserWorking = false, chatBrowserRetryUrl = null)
            }
            return result
        } catch (failure: BrowserFailure) {
            _state.update {
                if (it.chatPage !== page) it
                else it.copy(chatBrowserWorking = false,
                    chatBrowserError = browserNoticeCopy(failure.code, failure.message).text,
                    chatBrowserRetryUrl = page.url.takeIf { failure.code == "browser_renderer_unavailable" })
            }
            throw failure
        } catch (cancelled: CancellationException) {
            _state.update {
                if (it.chatPage !== page) it else it.copy(chatPage = null, chatBrowserWorking = false)
            }
            throw cancelled
        }
    }

    /**
     * The card's explicit Try again. Runs a fresh open, not a replay of the failed tool call,
     * so the run journal's refusal of the old action does not block the user's own retry.
     */
    internal fun retryChatBrowser() {
        val state = _state.value
        val url = state.chatBrowserRetryUrl?.takeIf { it.isNotBlank() } ?: return
        if (!backend.current.value.builtIn || state.chatBrowserWorking) return
        _state.update {
            if (it.chatBrowserRetryUrl != url) it
            else it.copy(chatPage = it.chatPage ?: BrowserChatPage(url), chatBrowserWorking = true,
                chatBrowserError = null, chatBrowserRetryUrl = null)
        }
        scope.launch {
            try {
                val result = openVisual(url, userInitiated = false,
                    projectPreview = BrowserAuthGuard.isLoopback(url), agentAction = true)
                _state.update {
                    it.copy(chatPage = BrowserChatPage(result.url, result.title,
                            result.text.orEmpty().take(320)),
                        chatBrowserWorking = false, chatBrowserError = null, chatBrowserRetryUrl = null)
                }
            } catch (failure: BrowserFailure) {
                val notice = browserNoticeCopy(failure.code, failure.message)
                _state.update {
                    it.copy(chatPage = it.chatPage ?: BrowserChatPage(url),
                        chatBrowserWorking = false, chatBrowserError = notice.text,
                        chatBrowserRetryUrl = url.takeIf { failure.code == "browser_renderer_unavailable" })
                }
            } catch (cancelled: CancellationException) {
                _state.update { it.copy(chatBrowserWorking = false) }
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(chatPage = it.chatPage ?: BrowserChatPage(url), chatBrowserWorking = false,
                        chatBrowserError = "The browser action could not finish.", chatBrowserRetryUrl = null)
                }
            }
        }
    }

    suspend fun open(rawUrl: String, newWindow: Boolean = false, projectPreview: Boolean = false): BrowserOpenResult =
        openText(rawUrl, newWindow, projectPreview)

    /** Invisible AI text path: fetch and parse without touching screen state. */
    suspend fun openText(rawUrl: String, newWindow: Boolean = false, projectPreview: Boolean = false,
                         sourceText: Boolean = false): BrowserOpenResult =
        actionLock.withLock {
            val normalized = BrowserUrlPolicy.normalize(rawUrl)
            try {
                openTextLocked(normalized, newWindow, projectPreview, sourceText)
            } catch (failure: BrowserFailure) {
                if (failure.code != "browser_captcha") throw failure
                val fallback = BrowserSearchPolicy.fallbackForCaptcha(normalized) ?: throw failure
                openTextLocked(fallback, newWindow, projectPreview, sourceText).copy(
                    searchFallbackFrom = normalized,
                    note = "Google's unusual-traffic captcha was replaced with a DuckDuckGo search.")
            }
        }

    private suspend fun openTextLocked(url: String, newWindow: Boolean, projectPreview: Boolean,
                                   sourceText: Boolean): BrowserOpenResult {
        requireCurrentAction()
        markActionDispatched()
        cancelRecovery()
        val page = readerService.fetchPage(url, visibleOnly = true, sourceText = sourceText)
        val document = page.document
        withContext(Dispatchers.Main.immediate) {
            if (renderer != null && !_state.value.visible && !_state.value.teardownRequested) {
                requestRendererTeardown()
            }
            historyView = null
            startMemoryBudget()
            activeUrl = document.url
            activeTitle = document.title
            elementRefs = emptyList()
            navigateReader()
            textPage = page
            refreshBudget(publish = false)
            if (newWindow || activeWindowId == null) createWindow(document.url, publish = false)
            recordVisit(document.url, projectPreview || BrowserAuthGuard.isLoopback(url), publish = false)
            updateActiveWindow(document.url, document.title, publish = false)
        }
        return BrowserOpenResult(document.url, document.title, document.chunks.size,
            document.needsRenderer, budget.tier, budget.capMb,
            httpStatus = page.httpStatus, nodeCount = page.nodeCount,
            hasCanvas = page.hasCanvas, jsEnabled = _state.value.allowJs,
            text = document.chunks.firstOrNull()?.text,
            contentType = page.contentType, pdf = page.pdf, pdfBytes = page.pdfBytes,
            note = if (page.pdf) document.text else null)
    }

    /** Full visual load for a human or an agent interaction. */
    suspend fun openVisual(rawUrl: String, userInitiated: Boolean = true,
                           newWindow: Boolean = false, projectPreview: Boolean = false,
                           agentAction: Boolean = false, hardReload: Boolean = false): BrowserOpenResult =
        actionLock.withLock {
            val normalized = BrowserUrlPolicy.normalize(rawUrl)
            val first = openVisualLocked(normalized, userInitiated, newWindow, projectPreview,
                agentAction, hardReload)
            val fallback = BrowserSearchPolicy.fallbackForCaptcha(normalized, first.url)
            if (fallback == null) first
            else openVisualLocked(fallback, userInitiated, newWindow, projectPreview,
                agentAction, hardReload).copy(
                    searchFallbackFrom = first.url,
                    note = "Google's unusual-traffic captcha was replaced with a DuckDuckGo search.")
        }

    private suspend fun openVisualLocked(url: String, userInitiated: Boolean,
                                     newWindow: Boolean, projectPreview: Boolean,
                                     agentAction: Boolean, hardReload: Boolean): BrowserOpenResult {
        idleJob?.cancel(); idleJob = null
        idleArming.onActivity()
        cancelRecovery()
        val sameLoaded = liveRenderer?.url?.substringBefore('#') == url.substringBefore('#') &&
            _state.value.pageReady
        val hard = hardReload || sameLoaded
        if (userInitiated) {
            unreportedDeath.set(null)
            if (_state.value.error == PAINT_WATCHDOG_ERROR && url == activeUrl && liveRenderer != null) {
                paintWatchdog.reset()
                requestRendererTeardown()
            }
        }
        historyView = null
        startMemoryBudget()
        if (newWindow && activeWindowId != null) saveActiveSnapshot()
        activeUrl = url
        pendingMainFrameError = null
        lastMainHttpStatus = null
        lastHttpWarning = null
        elementRefs = emptyList()
        navigateReader()
        refreshBudget(publish = true)
        if (newWindow || activeWindowId == null) {
            resetNativeHistoryOnFinish = renderer != null && !_state.value.teardownRequested
            createWindow(url, publish = userInitiated)
        }
        activeUrl = url
        textPage = null
        unparkRenderer()
        // Wait until ensureRenderer() eligibility checks pass before flipping rendererVisible.
        _state.update {
            it.copy(visible = it.visible || userInitiated,
                pageReady = false, visualScreenshot = null,
                url = url, mode = BrowserMode.Renderer,
                readerMode = false, error = null, errorRetry = false, notice = null,
                loadValveNotice = null)
        }
        val view = ensureRenderer(showWatch = !userInitiated, agentAction = agentAction)
        loadForInteraction(view, url, waitForExistingLoad = true, forceLoad = hard, hardReload = hard)
        awaitLaidOut(view)
        pendingMainFrameError?.let { throw it }
        schedulePostLoadBudgetChecks()
        activeUrl = view.url ?: url
        activeTitle = view.title.orEmpty()
        recordVisit(activeUrl, projectPreview || BrowserAuthGuard.isLoopback(url), publish = userInitiated)
        updateActiveWindow(activeUrl, activeTitle, publish = userInitiated)
        _state.update {
            it.copy(url = activeUrl, title = activeTitle, mode = BrowserMode.Renderer,
                pageReady = true, fidelity = BrowserFidelity.Reloaded,
                activeWindowId = activeWindowId,
                windows = if (userInitiated) windowSummaries() else it.windows)
        }
        val probe = if (!_state.value.allowJs) null else runCatching {
            BrowserPageProbeParser.parse(evaluate(view, BrowserPageScripts.probe))
        }.getOrNull()
        if (probe != null) {
            lastPageProbe = probe
            probe.shader?.let(shaderTracker::update)
        }
        val vw = withContext(Dispatchers.Main) { view.width }
        val vh = withContext(Dispatchers.Main) { view.height }
        val density = withContext(Dispatchers.Main) {
            runCatching { view.resources.displayMetrics.density.toDouble() }.getOrNull()
        }
        val dpr = probe?.devicePixelRatio?.takeIf { it > 0.0 }
            ?: density?.takeIf { it > 0.0 && vw > 0 } ?: 0.0
        val cssWidth = probe?.cssWidth?.takeIf { it > 0 }
            ?: if (dpr > 0.0) (vw / dpr).toInt() else 0
        val cssHeight = probe?.cssHeight?.takeIf { it > 0 }
            ?: if (dpr > 0.0) (vh / dpr).toInt() else 0
        val stale = probe?.cachedScripts.orEmpty().map { it.url }
        return BrowserOpenResult(activeUrl, activeTitle, 0, false, budget.tier, budget.capMb,
            httpStatus = lastMainHttpStatus,
            httpWarning = lastHttpWarning ?: lastMainHttpStatus?.takeIf { it >= 400 }?.let {
                "Server returned HTTP $it. Check preview_entry or server routes."
            },
            nodeCount = probe?.nodeCount ?: 0,
            hasCanvas = probe?.hasCanvas ?: ((probe?.canvasCount ?: 0) > 0),
            jsEnabled = _state.value.allowJs,
            viewportWidth = vw, viewportHeight = vh, surface = BrowserSurface.Visual,
            devicePixelRatio = dpr, cssViewportWidth = cssWidth, cssViewportHeight = cssHeight,
            staleModuleWarning = if (stale.isNotEmpty()) probe?.staleModuleWarning else null,
            staleModules = stale,
            hardReloaded = hard)
    }

    /**
     * Same-origin, bounded synchronous JS evaluation. Promises are not awaited; use
     * waitFor for async conditions. Auth surfaces and cross-origin navigation are
     * refused before and after the call.
     */
    suspend fun eval(
        expression: String,
        expectedOrigin: String? = null,
        timeoutMs: Long = 2_000L,
    ): BrowserEvalResult = actionLock.withLock {
        requireNoPageModal()
        if (activeUrl.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        if (!_state.value.allowJs) {
            throw BrowserFailure("browser_js_disabled",
                "JavaScript is disabled. Enable JavaScript in browser settings or use browser_read.")
        }
        val expected = expectedOrigin?.takeIf { it.isNotBlank() }
        if (expected != null && BrowserEvalPolicy.originOf(expected) == null) {
            throw BrowserFailure("browser_origin_mismatch",
                "expected_origin is not an http(s) origin. Pass an origin such as http://127.0.0.1:45179.")
        }
        val view = ensureRenderer()
        loadInteraction(view)
        awaitLaidOut(view)
        val (raw, actualOrigin) = withContext(Dispatchers.Main.immediate) {
            requireRenderer(view)
            val liveUrl = view.url ?: activeUrl
            val currentOrigin = BrowserEvalPolicy.originOf(liveUrl)
                ?: throw BrowserFailure("browser_origin_mismatch",
                    "The live page has no http(s) origin. browser_eval only runs on http(s) pages; use browser_read.")
            if (expected != null && BrowserEvalPolicy.originOf(expected) != currentOrigin) {
                throw BrowserFailure("browser_origin_mismatch",
                    "Expected origin $expected but the live page is $currentOrigin. Re-open the expected page with browser_open.")
            }
            val wrapped = try {
                BrowserEvalPolicy.wrapScript(expression, maxChars = BrowserEvalPolicy.MAX_SCRIPT_CHARS)
            } catch (e: IllegalArgumentException) {
                throw BrowserFailure("invalid_arguments", e.message ?: "The JS expression is invalid or too large.")
            }
            val timeout = timeoutMs.coerceIn(100L, 5_000L)
            readerDirty = true
            markPageAction()
            val reply = withTimeoutOrNull(timeout) { evalScript(view, wrapped) }
            val afterUrl = renderer?.takeIf { it === view && !_state.value.teardownRequested }?.url ?: activeUrl
            val afterOrigin = BrowserEvalPolicy.originOf(afterUrl)
            if (afterOrigin != currentOrigin) {
                throw BrowserFailure("browser_origin_mismatch",
                    "The page navigated to ${afterOrigin ?: "an unknown origin"} during evaluation. Re-open $liveUrl and check the page before retrying.")
            }
            requireRenderer(view)
            if (reply == null) throw BrowserFailure("browser_eval_timeout",
                "Script evaluation timed out after ${timeout}ms. Simplify the expression or call browser_reset(reopen=true) if page JS hung.")
            reply to currentOrigin
        }
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val bounded = BrowserEvalPolicy.boundJson(clean)
        val payload = runCatching { org.json.JSONObject(bounded.json) }.getOrElse {
            throw BrowserFailure("browser_eval_exception",
                "The page returned an unreadable JS result. Retry with a simpler expression or inspect browser_console.")
        }
        payload.put("origin", actualOrigin)
        payload.put("truncated", payload.optBoolean("truncated", bounded.truncated))
        BrowserEvalResult(payload.toString(), actualOrigin)
    }

    internal var evalScript: suspend (WebView, String) -> String = { view, script ->
        evaluate(view, script)
    }

    internal var loadInteraction: suspend (WebView) -> Unit = { view ->
        loadForInteraction(view, activeUrl)
    }

    internal var rendererLayoutTimeoutMs: Long = 4_000L

    internal suspend fun awaitLaidOut(view: WebView, timeoutMs: Long = rendererLayoutTimeoutMs) {
        fun outcome(): LayoutWait = layoutWait(
            width = view.width, height = view.height,
            rendererLost = rendererWasLost(
                teardownRequested = _state.value.teardownRequested,
                released = releasedRenderer?.get(),
                current = renderer,
                view = view,
            ),
        )
        if (withContext(Dispatchers.Main) { outcome() } == LayoutWait.Ready) return
        withContext(Dispatchers.Main) { view.requestLayout() }
        val finished = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            while (true) {
                when (withContext(Dispatchers.Main) { outcome() }) {
                    LayoutWait.Ready -> return@withTimeoutOrNull true
                    LayoutWait.LostRenderer -> return@withTimeoutOrNull false
                    LayoutWait.Waiting -> delay(16L)
                }
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        if (!finished) {
            rendererFailure?.let { throw observed(it) }
            if (withContext(Dispatchers.Main) { outcome() } == LayoutWait.LostRenderer) {
                throw BrowserFailure("browser_renderer_lost", "The page view was released before it was ready. Try opening it again.")
            }
            val failure = BrowserFailure("browser_renderer_unavailable",
                "The page view did not get a usable size in ${timeoutMs}ms. Reopen it or call browser_reset(reopen=true).")
            withContext(Dispatchers.Main.immediate) { if (renderer === view) failRenderer(failure) }
            throw failure
        }
    }

    /** Non-destructive health probe. Never creates or attaches a renderer. */
    suspend fun status(): BrowserStatusResult {
        val ownPss = withContext(Dispatchers.Default) { runCatching { memoryProbe.ownPssBytes() }.getOrNull() }
        val probe = withContext(Dispatchers.Main.immediate) { probePageForStatus() }
        return withContext(Dispatchers.Main.immediate) { currentStatus(ownPss, probe) }
    }

    private suspend fun probePageForStatus(): BrowserPageProbe? {
        val view = liveRenderer ?: return null
        if (!_state.value.allowJs || _state.value.readerMode || !_state.value.pageReady) return null
        val reply = CompletableDeferred<String>()
        try {
            val sent = withContext(Dispatchers.Main.immediate) {
                if (view !== liveRenderer) return@withContext false
                view.evaluateJavascript(BrowserPageScripts.probe) { reply.complete(it.orEmpty()) }
                true
            }
            if (!sent) return null
            val raw = withTimeoutOrNull(350L) { awaitReply(view, reply) } ?: return null
            val parsed = BrowserPageProbeParser.parse(raw) ?: return null
            if (view === liveRenderer) {
                lastPageProbe = parsed
                parsed.shader?.let(shaderTracker::update)
            }
            return parsed
        } catch (_: BrowserFailure) {
            return null
        } catch (_: Exception) {
            return null
        }
    }

    private fun currentStatus(ownPss: Long?, probe: BrowserPageProbe?): BrowserStatusResult {
        refreshBudget(publish = false)
        val view = renderer?.takeUnless { _state.value.teardownRequested || rendererFailure != null }
        val rendererAlive = view != null
        val width = view?.width ?: 0
        val height = view?.height ?: 0
        val loopback = budget.loopbackExempt || BrowserAuthGuard.isLoopback(activeUrl)
        val guide = BrowserGovernor.tierGuide(budget.tier, loopback)
        val readerMode = textPage != null || (!rendererAlive && rendererFailure == null &&
            readerCache.cached()?.url == activeUrl)
        val readerReady = textPage?.let { it.document.chunks.isNotEmpty() } == true ||
            (!rendererAlive && rendererFailure == null && readerCache.cached()?.chunks?.isNotEmpty() == true)
        val readerCapable = readerMode || rendererAlive || readerReady
        val alive = rendererAlive || readerReady
        val blocked = !rendererAlive && !readerMode && activeUrl.isNotBlank() && budget.tier == BrowserTier.NoRenderer
        val frozen = rendererAlive && !readerMode && probe != null && probe.frozenNow()
        val healthy = when {
            readerMode -> readerReady
            rendererFailure != null -> false
            rendererAlive -> width > 1 && height > 1 && _state.value.pageReady && !frozen
            else -> false
        }
        val modal = _state.value.modal
        val hiddenHint = when {
            probe?.hidden == true ->
                "The page is frozen: document.hidden=true, so animation frames are paused. " +
                    "Bring the page to the foreground or call browser_shot(frames=1), then retry."
            frozen && probe?.sinceLastFrameMs != null ->
                "The page is frozen: no frame painted for ${probe?.sinceLastFrameMs}ms. " +
                    "Call browser_shot(frames=1) to step a frame or browser_reset(reopen=true)."
            frozen ->
                "The page is frozen: no animation frame has painted yet. " +
                    "Call browser_shot(frames=1) to step a frame or browser_reset(reopen=true)."
            else -> null
        }
        val hint = when {
            modal != null -> "page_modal_blocked: a JavaScript ${modal.kind.name.lowercase()} dialog is showing. " +
                "Call browser_reset(reopen=true) to clear it."
            rendererFailure != null && !readerMode -> rendererFailure?.message
            blocked -> BrowserGovernor.refusalReason(budget)
            rendererAlive && (width <= 1 || height <= 1) ->
                "Viewport is degenerate (1x1). Call browser_reset(reopen=true) to rebuild the renderer."
            readerMode && readerReady && !rendererAlive -> "Reader text is ready without a renderer; browser_read and " +
                "browser_find work. Rendered actions need a renderer."
            hiddenHint != null -> hiddenHint
            else -> null
        }
        val display = app.resources.displayMetrics
        val displayDpr = display.density.takeIf { it > 0f }?.toDouble() ?: 0.0
        val readerViewport = readerMode && readerReady && !rendererAlive
        val viewportWidth = if (readerViewport) display.widthPixels else width
        val viewportHeight = if (readerViewport) display.heightPixels else height
        val density = if (readerViewport) displayDpr
            else view?.let { runCatching { it.resources.displayMetrics.density.toDouble() }.getOrNull() }
        val dpr = probe?.devicePixelRatio?.takeIf { it > 0.0 }
            ?: density?.takeIf { it > 0.0 && viewportWidth > 0 } ?: 0.0
        val cssWidth = probe?.cssWidth?.takeIf { it > 0 }
            ?: if (dpr > 0.0) (viewportWidth / dpr).toInt() else 0
        val cssHeight = probe?.cssHeight?.takeIf { it > 0 }
            ?: if (dpr > 0.0) (viewportHeight / dpr).toInt() else 0
        return BrowserStatusResult(
            alive = alive,
            healthy = healthy,
            mode = when {
                readerMode -> "reader"
                rendererAlive -> "renderer"
                else -> "none"
            },
            url = textPage?.document?.url ?: _state.value.url.ifBlank { activeUrl },
            title = textPage?.document?.title ?: _state.value.title.ifBlank { activeTitle },
            tier = budget.tier,
            capMb = budget.capMb,
            loopbackExempt = loopback,
            tierAllows = guide.summary,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            pageReady = (readerMode && readerReady) || (rendererAlive && _state.value.pageReady),
            allowJs = _state.value.allowJs,
            jsErrors = consoleBuffer.errorCount(),
            lastError = if (readerMode) consoleBuffer.lastErrorMessage() else rendererFailure?.message
                ?: if (blocked) BrowserGovernor.refusalReason(budget) else consoleBuffer.lastErrorMessage(),
            hint = hint,
            modal = modal,
            systemAvailableMiB = availableMemBytes()?.takeIf { it > 0L }?.div(BrowserGovernor.MIB),
            ownPssMiB = ownPss?.takeIf { it > 0L }?.div(BrowserGovernor.MIB),
            pressureEstimateMiB = budget.observedMb,
            devicePixelRatio = dpr,
            cssViewportWidth = cssWidth,
            cssViewportHeight = cssHeight,
            documentHidden = probe?.hidden,
            visibilityState = probe?.visibilityState,
            frameCount = probe?.frameCount,
            lastFrameMs = probe?.lastFrameMs,
            sinceLastFrameMs = probe?.sinceLastFrameMs,
            frozen = frozen,
            shader = shaderTracker.snapshot(),
            rendererAlive = rendererAlive,
            readerReady = readerReady,
            readerCapable = readerCapable,
            viewportSource = when {
                rendererAlive -> "renderer"
                readerViewport -> "display"
                else -> "none"
            },
        )
    }

    suspend fun reset(reopen: Boolean = true, clearStorage: Boolean = false): BrowserResetResult {
        requireCurrentAction()
        tabLoadJob?.cancel()
        tabLoadJob = null
        if (!reopen) {
            retireBrowserUse()
            dismissChatPreview()
        }
        val previousUrl = activeUrl.ifBlank { _state.value.url }
        cancelRecovery()
        restartLimit.reset()
        paintWatchdog.reset()
        postLoadBudgetJob?.cancel(); postLoadBudgetJob = null
        paintRecoveryJob?.cancel(); paintRecoveryJob = null
        readerSampleJob?.cancel(); readerSampleJob = null
        paintWatchdogJob?.cancel(); paintWatchdogJob = null
        pendingSnapshotRestore = null
        pendingGoneJob?.cancel(); pendingGoneJob = null
        pendingGoneView = null
        forceDestroyed = null
        rotationScroll.clear()
        lastPaintedFrame = null
        rendererFailure = null
        rendererStartFailure = null
        unreportedDeath.set(null)
        pageLoading = false
        readerDirty = true
        readerCache.invalidate()
        textPage = null
        elementRefs = emptyList()
        resetPageDiagnostics()
        liveRenderer?.clearCache(true)
        _state.update {
            it.copy(error = null, notice = null, loadValveNotice = null,
                visualScreenshot = null, pageReady = false,
                downloadPrompt = null, budgetCloseAction = false)
        }
        requestRendererTeardown()
        val stopped = withTimeoutOrNull(3_000L) {
            while (renderer != null || _state.value.teardownRequested) delay(50L)
            true
        } == true
        if (!stopped) {
            renderer?.let { held -> releaseRenderer(held) }
            finishRendererTeardown(null)
        }
        teardownWatchdog?.cancel(); teardownWatchdog = null
        pendingRestart = null
        activeTitle = ""
        activeWindowId?.let { id -> windows[id]?.let { snapshot ->
            val clean = snapshot.copy(title = "", scrollY = 0, formFields = emptyMap(),
                fidelity = BrowserFidelity.Reloaded)
            windows[id] = clean
            snapshots.save(clean)
        } }
        baselineOwnPss = 0L
        baselineAvailMem = 0L
        lastOwnGrowthBytes = 0L
        observedBrowserBytes = 0L
        _state.update {
            it.copy(activeWindowId = activeWindowId, windows = windowSummaries(),
                url = if (reopen) it.url else previousUrl, title = "",
                rendererVisible = false, pageReady = false, visualScreenshot = null,
                error = null, notice = null, loadValveNotice = null,
                mode = BrowserMode.Reader, fidelity = BrowserFidelity.Reloaded,
                teardownRequested = false)
        }
        var storageCleared = false
        if (clearStorage) {
            requireCurrentAction()
            markActionDispatched()
            runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
            storageCleared = true
        }
        var reopened = false
        var url = previousUrl
        var title = ""
        var width = 0
        var height = 0
        var detail: String? = null
        if (reopen && previousUrl.isNotBlank()) {
            if (budget.tier == BrowserTier.NoRenderer) {
                detail = "Renderer reset succeeded, but memory tier norenderer blocks reopening the renderer. Use browser_read or open in the phone's browser."
            } else {
                markChatBrowserWork(BrowserChatPage(previousUrl))
                val result = openVisual(previousUrl, userInitiated = false,
                    projectPreview = BrowserAuthGuard.isLoopback(previousUrl), agentAction = true)
                reopened = true
                url = result.url
                title = result.title
                withContext(Dispatchers.Main) {
                    width = renderer?.width ?: 0
                    height = renderer?.height ?: 0
                }
            }
        } else if (reopen) {
            detail = "There was no previous URL to reopen."
        }
        val alive = renderer != null && !_state.value.teardownRequested && rendererFailure == null
        return BrowserResetResult(true, true, storageCleared, reopened, previousUrl, url,
            title, width, height, budget.tier, alive, detail)
    }

    internal suspend fun waitFor(condition: BrowserWaitCondition, timeoutMs: Long, pollMs: Long): BrowserWaitResult {
        if (activeUrl.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        if ((condition.needsDom || condition.js != null) && !_state.value.allowJs) {
            throw BrowserFailure("browser_js_disabled", "JavaScript is disabled. Wait for an exact URL or use browser_read.")
        }
        val started = SystemClock.elapsedRealtime()
        val matchedUrl = withTimeoutOrNull(timeoutMs) {
            if (!condition.needsDom && condition.js == null) waitForUrl(condition, pollMs)
            else waitOnPage(condition, pollMs)
        }
        return BrowserWaitResult(matchedUrl != null, SystemClock.elapsedRealtime() - started,
            matchedUrl ?: currentUrl(), _state.value.title, condition.describe())
    }

    private suspend fun waitForUrl(condition: BrowserWaitCondition, pollMs: Long): String {
        while (true) {
            val url = actionLock.withLock {
                requireNoPageModal()
                withContext(Dispatchers.Main.immediate) {
                    if (textPage != null) activeUrl.ifBlank { _state.value.url }
                    else liveRenderer?.url ?: activeUrl.ifBlank { _state.value.url }
                }
            }
            if (condition.url == null && url.isNotBlank()) return url
            if (url == condition.url) return url
            delay(pollMs)
        }
    }

    private suspend fun waitOnPage(condition: BrowserWaitCondition, pollMs: Long): String {
        val view = actionLock.withLock {
            requireNoPageModal()
            val fromReader = textPage != null
            val view = ensureRenderer()
            // A live tab may have redirected or changed its fragment since the last page-finished callback.
            if (fromReader || withContext(Dispatchers.Main) { BrowserUrlPolicy.isBlankTab(view.url.orEmpty()) }) {
                loadInteraction(view)
            }
            if (condition.networkIdle) withContext(Dispatchers.Main) { installNetworkHook(view) }
            view
        }
        val scriptOrigin = if (condition.js == null) null else withContext(Dispatchers.Main) {
            BrowserEvalPolicy.originOf(view.url.orEmpty())
        }
        var quietSince = 0L
        var lastCount = -1
        var lastUrl: String? = null
        while (true) {
            val match = actionLock.withLock {
                requireNoPageModal()
                requireRenderer(view)
                val url = withContext(Dispatchers.Main) { view.url }
                if (url != lastUrl) lastCount = -1
                lastUrl = url
                if (condition.url != null && url != condition.url) return@withLock null

                if (condition.needsDom) {
                    val probe = waitProbe(view, condition)
                    if (condition.networkIdle) {
                        if (pageLoading || !probe.readyComplete || probe.inFlight != 0) {
                            lastCount = -1
                            return@withLock null
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (lastCount != probe.resourceCount) {
                            quietSince = now
                            lastCount = probe.resourceCount
                        }
                        if (now - quietSince < 500L) return@withLock null
                    }
                    if (!probe.selectorMatched || !probe.textMatched) return@withLock null
                }
                if (condition.js != null) {
                    val origin = withContext(Dispatchers.Main) { BrowserEvalPolicy.originOf(view.url.orEmpty()) }
                    if (scriptOrigin == null || origin != scriptOrigin) throw BrowserFailure("browser_origin_mismatch",
                        "The page origin changed. Inspect the new page before waiting on a JS condition.")
                    if (!evalPredicate(view, condition.js)) return@withLock null
                }
                // A redirect during the DOM probe cannot satisfy conditions on the previous URL.
                if (withContext(Dispatchers.Main) { view.url } != url) null else url ?: activeUrl
            }
            if (match != null) return match
            delay(pollMs)
        }
    }

    private data class WaitProbe(
        val selectorMatched: Boolean,
        val textMatched: Boolean,
        val readyComplete: Boolean,
        val inFlight: Int,
        val resourceCount: Int,
    )

    private suspend fun waitProbe(view: WebView, condition: BrowserWaitCondition): WaitProbe {
        val raw = evalScript(view, waitProbeScript(condition))
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val obj = runCatching { org.json.JSONObject(clean) }.getOrNull()
            ?: throw BrowserFailure("browser_wait_probe_failed", "The page did not return the wait condition.")
        if (obj.optBoolean("invalidSelector")) throw BrowserFailure("invalid_arguments", "Use a valid CSS selector.")
        return WaitProbe(
            selectorMatched = obj.optBoolean("selector", false),
            textMatched = obj.optBoolean("text", false),
            readyComplete = obj.optString("ready") == "complete",
            inFlight = obj.optInt("inFlight", -1),
            resourceCount = obj.optInt("resources", -1),
        )
    }

    private suspend fun evalPredicate(view: WebView, expression: String): Boolean {
        val wrapped = try { BrowserEvalPolicy.wrapScript(expression) } catch (e: IllegalArgumentException) {
            throw BrowserFailure("invalid_arguments", e.message ?: "The JS condition is not valid.")
        }
        val raw = withContext(Dispatchers.Main.immediate) {
            requireRenderer(view)
            markPageAction()
            withTimeoutOrNull(500L) { evalScript(view, wrapped) }
        } ?: return false
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val obj = runCatching { org.json.JSONObject(clean) }.getOrNull()
            ?: throw BrowserFailure("browser_wait_probe_failed", "The page did not return the JS condition.")
        if (!obj.optBoolean("ok", false)) throw BrowserFailure("browser_eval_exception",
            obj.optString("message", "The page could not run the JS condition."))
        return when (val value = obj.opt("value")) {
            is Boolean -> value
            is Number -> value.toDouble() != 0.0
            is String -> value.isNotEmpty() && value != "false" && value != "0"
            null, org.json.JSONObject.NULL -> false
            else -> true
        }
    }

    private fun waitProbeScript(condition: BrowserWaitCondition): String = """
        (function(){
          function visible(el){
            if(!el) return false;
            var cs=getComputedStyle(el);
            if(cs.display==='none'||cs.visibility==='hidden'||cs.visibility==='collapse'||
              parseFloat(cs.opacity)===0) return false;
            for(var parent=el.parentElement;parent;parent=parent.parentElement){
              if(parseFloat(getComputedStyle(parent).opacity)===0) return false;
            }
            var r=el.getBoundingClientRect();
            return r.width>0&&r.height>0;
          }
          var sel=${jsonString(condition.selector)};
          var txt=${jsonString(condition.text)};
          var gone=${condition.gone};
          var selMatch=true;
          if(sel){
            try { selMatch=Array.prototype.some.call(document.querySelectorAll(sel),visible)!==gone; }
            catch(e) { return JSON.stringify({invalidSelector:true}); }
          }
          var body=txt&&document.body?document.body.innerText:'';
          var textMatch=txt?(gone?body.indexOf(txt)<0:body.indexOf(txt)>=0):true;
          return JSON.stringify({selector:!!selMatch,text:!!textMatch,
            ready:document.readyState,inFlight:window.__rivetNetHook?(window.__rivetInFlight||0):-1,
            resources:(${condition.networkIdle}&&performance.getEntriesByType?performance.getEntriesByType('resource').length:0)});
        })()
    """.trimIndent()

    private fun installNetworkHook(view: WebView) {
        if (!_state.value.allowJs) return
        view.evaluateJavascript("""
          (function(){
            if(window.__rivetNetHook) return;
            window.__rivetNetHook=1; window.__rivetInFlight=0;
            var f=window.fetch;
            if(f){window.fetch=function(){window.__rivetInFlight++;
              return f.apply(this,arguments).finally(function(){window.__rivetInFlight--;});};}
            var send=XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.send=function(){window.__rivetInFlight++;
              this.addEventListener('loadend',function(){window.__rivetInFlight--;});
              return send.apply(this,arguments);};
          })()
        """.trimIndent(), null)
    }

    suspend fun classifyKeyTarget(spec: BrowserKeySpec, selector: String?): BrowserKeyTarget =
        actionLock.withLock {
            requireNoPageModal()
            if (activeUrl.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
            val view = ensureRenderer()
            loadForInteraction(view, activeUrl)
            val url = withContext(Dispatchers.Main) { view.url } ?: activeUrl
            keyTarget(view, spec, selector)
        }

    suspend fun pressKey(
        spec: BrowserKeySpec,
        selector: String? = null,
        action: BrowserKeyAction = BrowserKeyAction.Press,
        holdMs: Int = 50,
    ): BrowserKeyResult = actionLock.withLock {
        requireNoPageModal()
        if (activeUrl.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        val view = ensureRenderer()
        loadForInteraction(view, activeUrl)
        val beforeUrl = _state.value.url
        val beforeTitle = _state.value.title
        val url = withContext(Dispatchers.Main) { view.url } ?: activeUrl
        val target = keyTarget(view, spec, selector)
        if (target.sensitive) {
            throw BrowserFailure("browser_sensitive_field",
                "Rivet will not send keys to a password, one-time-code, or payment field. Use the page in your browser and type it yourself.")
        }
        if (!target.found) {
            throw BrowserFailure("browser_target",
                "Rivet couldn't find that key target. Check the selector or omit it to use the focused element.")
        }
        readerDirty = true
        withContext(Dispatchers.Main.immediate) { requireRenderer(view); markPageAction() }
        val clampedHold = holdMs.coerceIn(0, 2_000)
        val native = withContext(Dispatchers.Main) {
            view.isAttachedToWindow && view.hasWindowFocus()
        }
        var dispatched = "synthetic"
        if (native) {
            evaluate(view, keyCounterScript(), dispatch = false)
            withContext(Dispatchers.Main) {
                requireCurrentAction()
                requireRenderer(view)
                markPageAction()
                markActionDispatched()
                view.requestFocus()
                val downAt = SystemClock.uptimeMillis()
                fun event(code: Int, act: Int, at: Long) =
                    android.view.KeyEvent(at, at, act, code, 0, spec.metaState)
                when (action) {
                    BrowserKeyAction.Down -> view.dispatchKeyEvent(event(spec.keyCode,
                        android.view.KeyEvent.ACTION_DOWN, downAt))
                    BrowserKeyAction.Up -> view.dispatchKeyEvent(event(spec.keyCode,
                        android.view.KeyEvent.ACTION_UP, downAt))
                    BrowserKeyAction.Press -> {
                        view.dispatchKeyEvent(event(spec.keyCode,
                            android.view.KeyEvent.ACTION_DOWN, downAt))
                        if (clampedHold > 0) delay(clampedHold.toLong())
                        requireCurrentAction()
                        requireRenderer(view)
                        view.dispatchKeyEvent(event(spec.keyCode,
                            android.view.KeyEvent.ACTION_UP, downAt + clampedHold))
                    }
                }
            }
            if (action != BrowserKeyAction.Up) delay(16L)
            // A missing counter does not prove the native event was dropped.
            val counter = evaluate(view, "window.__rivetKeyCount||0", dispatch = false).trim().toIntOrNull()
            if (counter == null || counter < 1) throw BrowserFailure("outcome_unknown",
                "The page didn't confirm the key press. Check the page before trying again.")
            dispatched = "native"
        } else {
            syntheticKey(view, spec, action, target, url)
        }
        requireNoPageModal()
        recordVisit(url, publish = false)
        val changed = changeLine(beforeUrl, beforeTitle)
        BrowserKeyResult(spec.key, spec.modifiers.map { it.name.lowercase() }.sorted(),
            action.name.lowercase(), dispatched, url, changed, target.description)
    }

    private suspend fun keyTarget(view: WebView, spec: BrowserKeySpec, selector: String?): BrowserKeyTarget {
        val raw = evaluate(view, keyTargetScript(selector, spec.key), dispatch = false)
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        val obj = runCatching { org.json.JSONObject(clean) }.getOrNull()
            ?: return BrowserKeyTarget(false, false, false, "")
        return BrowserKeyTarget(
            found = obj.optBoolean("found", false),
            sensitive = obj.optBoolean("sensitive", false),
            risky = obj.optBoolean("risky", false),
            description = obj.optString("description", "").take(120),
        )
    }

    private suspend fun syntheticKey(
        view: WebView,
        spec: BrowserKeySpec,
        action: BrowserKeyAction,
        target: BrowserKeyTarget,
        url: String,
    ) {
        evaluate(view, keyDispatchScript(spec, action, target.description))
    }

    private fun keyCounterScript(): String = """
        (function(){
          if(!window.__rivetKeyHook){
            window.__rivetKeyHook=1;
            window.addEventListener('keydown',function(){window.__rivetKeyCount=(window.__rivetKeyCount||0)+1;},true);
            window.addEventListener('keyup',function(){window.__rivetKeyCount=(window.__rivetKeyCount||0)+1;},true);
          }
          window.__rivetKeyCount=0;
          return '1';
        })()
    """.trimIndent()

    private fun keyTargetScript(selector: String?, key: String): String = """
        (function(){
          var sel=${jsonString(selector)};
          var ref=sel?/^#(\d+)$/.exec(sel):null;
          var el=ref?[].slice.call(document.querySelectorAll('a,button,input,[role=button]'))[parseInt(ref[1],10)-1]||null:(sel?document.querySelector(sel):document.activeElement);
          if(!el) return JSON.stringify({found:false,sensitive:false,risky:false,description:''});
          var type=(el.getAttribute('type')||el.type||'text').toLowerCase();
          var ac=(el.getAttribute('autocomplete')||'').toLowerCase();
          var hint=(el.getAttribute('name')||'')+' '+(el.getAttribute('placeholder')||'')+' '+(el.getAttribute('aria-label')||'')+' '+ac;
          var sensitive=type==='password'||type==='hidden'||type==='file'||
            /one-time-code|cc-|current-password|new-password/.test(ac)||
            /pass(word|cod)|otp|one.?time|card|cvv|cvc|security.?code/i.test(hint);
          var form=el.closest('form');
          var label=(el.innerText||el.value||el.getAttribute('aria-label')||'').trim();
          var risky=(type==='submit'||(form&&(el.type==='submit'||/submit|send|publish|pay|buy|post|delete|confirm/i.test(label))));
          try { el.focus(); } catch(e) {}
          return JSON.stringify({found:true,sensitive:!!sensitive,risky:!!risky,description:label||type||el.tagName});
        })()
    """.trimIndent()

    private fun keyDispatchScript(
        spec: BrowserKeySpec,
        action: BrowserKeyAction,
        target: String,
    ): String = """
        (function(){
          var el=document.activeElement||document.body||document;
          var key=${jsonString(spec.key)};
          var code=${jsonString(spec.code)};
          var codeNum=${spec.keyCode};
          var charNum=${spec.charCode};
          var init={key:key,code:code,keyCode:codeNum,which:codeNum,charCode:charNum,
            bubbles:true,cancelable:true,ctrlKey:${spec.ctrlKey},shiftKey:${spec.shiftKey},
            altKey:${spec.altKey},metaKey:${spec.metaKey}};
          var printable=key.length===1||key==='Enter';
          function fire(type){var e;try{e=new KeyboardEvent(type,init);}catch(x){
            e=document.createEvent('Event');e.initEvent(type,true,true);
            for(var k in init)e[k]=init[k];}el.dispatchEvent(e);}
          if('${action.name.lowercase()}'!=='up'){fire('keydown');if(printable)fire('keypress');}
          if('${action.name.lowercase()}'!=='down'){fire('keyup');}
          return '1';
        })()
    """.trimIndent()

    suspend fun read(chunk: Int = 0, visibleOnly: Boolean = true, offset: Int? = null,
                     runId: String? = null): BrowserReadResult =
        try {
            withReadLock(runId) {
                val runMarker = runProgress.value?.marker
                markChatBrowserWork()
                val document = documentForRead(visibleOnly)
                if (document.needsRenderer && BrowserGovernor.canOpenRenderer(budget.tier, interaction = true)) {
                    throw BrowserFailure("browser_needs_renderer",
                        "This page needs the renderer for readable text. Rivet will start a quiet visual session.")
                }
                if (document.chunks.isEmpty()) {
                    throw captchaUrlNow()?.let(BrowserSearchPolicy::captchaFailure)
                        ?: BrowserFailure("browser_empty", "This page has no readable text.")
                }
                val index = offset?.let { ReaderExtractor.chunkIndexForOffset(document.text.length, it) } ?: chunk
                if (index !in document.chunks.indices) {
                    throw BrowserFailure("browser_chunk_out_of_range",
                        "Chunk ${chunk} is outside 0..${document.chunks.lastIndex}.")
                }
                val selected = document.chunks[index]
                runProgress.update { progress ->
                    progress?.takeIf { it.marker == runMarker }?.copy(readUrl = document.url, readChunk = index)
                        ?: progress
                }
                BrowserReadResult(document.url, document.title, index, document.chunks.size,
                    selected.anchor, selected.text, index == document.chunks.lastIndex,
                    if (textPage == null) elementRefs else emptyList())
            }
        } catch (failure: BrowserFailure) {
            val captchaUrl = captchaUrlNow()
            if (captchaUrl != null && failure.code in setOf(
                    "browser_page_changed", "browser_page_loading", "browser_empty")) {
                throw BrowserSearchPolicy.captchaFailure(captchaUrl)
            }
            throw failure
        }

    suspend fun find(text: String, runId: String? = null): List<ReaderHit> =
        findDetailed(text, runId).hits

    suspend fun findDetailed(text: String, runId: String? = null): ReaderFindResult = withReadLock(runId) {
        markChatBrowserWork()
        val document = documentForRead(visibleOnly = true)
        if (document.needsRenderer && BrowserGovernor.canOpenRenderer(budget.tier, interaction = true)) {
            throw BrowserFailure("browser_needs_renderer",
                "This page needs the renderer for searchable text. Rivet will start a quiet visual session.")
        }
        ReaderExtractor.findDetailed(document.text, text)
    }

    private suspend inline fun <T> withReadLock(runId: String?, action: () -> T): T {
        // A slow visual recovery owns the action lock. Wait for it outside the normal 5s busy gate.
        val restoring = withContext(Dispatchers.Main.immediate) {
            pendingRestart?.takeIf { it.restoring }
        }
        if (restoring != null && !restoring.finished.await()) throw changedDuringRecovery()
        return actionLock.withLock {
            if (runId != null && !uploads.owns(runId)) throw changedDuringRecovery()
            if (restoring != null) requireReadOwner(restoring.page)
            action()
        }
    }

    private suspend fun documentForRead(visibleOnly: Boolean): ReaderDocument {
        val before = recoveryPage()
        val restart = withContext(Dispatchers.Main.immediate) {
            if (pendingRestart != null) currentRestart() ?: throw changedDuringRecovery() else null
        } ?: try {
            return currentDocument(visibleOnly)
        } catch (failure: BrowserFailure) {
            if (failure.code != "browser_renderer_died" && failure.code != "browser_renderer_lost") throw failure
            pendingRestart?.takeIf { it.page == before } ?: throw failure
        }
        requireReadOwner(restart.page)
        restartRenderer(restart)
        requireReadOwner(restart.page)
        val document = readRenderedDocument(visibleOnly)
        requireReadOwner(restart.page)
        return document
    }

    private suspend fun requireReadOwner(page: RecoveryPage) {
        requireCurrentAction()
        if (page != recoveryPage() || !anonymousRecovery(page.url)) throw changedDuringRecovery()
    }

    private suspend fun currentDocument(visibleOnly: Boolean): ReaderDocument {
        unreportedDeath.getAndSet(null)?.let { throw it }
        textPage?.let { page ->
            if (visibleOnly || page.rawHtml == null) return page.document
            return ReaderExtractor.extract(page.rawHtml, page.document.url, false)
        }
        rendererFailure?.takeIf { it.code == "browser_renderer_died" }?.let { throw it }
        rendererFailure?.let { throw observed(it) }
        val view = liveRenderer
        if (view != null && activeUrl.isNotBlank()) {
            withContext(Dispatchers.Main.immediate) { awaitDocument(view) }
            return renderedReaderDocument(visibleOnly)
        }
        return readerCache.cached(visibleOnly) ?: throw BrowserFailure("browser_not_open", "Open a page first.")
    }

    /** Text read found a DOM-only page: start a quiet visual session, no card yet. */
    suspend fun escalateForRead() = actionLock.withLock {
        val view = ensureRenderer(showWatch = false)
        loadForInteraction(view, activeUrl)
    }

    /** The explicit in-browser Reader toggle; this is allowed to change screen state. */
    suspend fun showReader() = actionLock.withLock {
        if (activeUrl.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        val cached = textPage?.document ?: readerCache.cached()
        val document = if (cached != null && cached.url == activeUrl) cached
        else if (renderer != null && activeUrl.isNotBlank()) readRenderedDocument()
        else readerService.fetch(activeUrl).also {
            readerCache.record(readerCache.navigationToken, it)
        }
        val first = document.chunks.firstOrNull()
        readerSampleJob?.cancel()
        readerSampleJob = null
        setReaderMode(true)
        _state.update {
            it.copy(readerMode = true, readerText = first?.text.orEmpty(),
                chunkIndex = 0, chunkCount = document.chunks.size,
                chunkAnchor = first?.anchor.orEmpty(), needsRenderer = document.needsRenderer,
                url = document.url, title = document.title)
        }
    }

    fun hideReader() {
        setReaderMode(false)
    }

    /** The only writer of readerMode and the renderer pause/visibility state. */
    private fun setReaderMode(enabled: Boolean, verifyPaint: Boolean = true) {
        _state.update { it.copy(readerMode = enabled) }
        val view = liveRenderer ?: return
        val surface = object : RendererSurface {
            override fun pause() { view.onPause() }
            override fun setVisible(visible: Boolean) {
                view.visibility = if (visible) android.view.View.VISIBLE else android.view.View.INVISIBLE
            }
            override fun resume() { view.onResume() }
        }
        if (enabled) {
            ReaderPark.apply(surface, ReaderPark.Mode.ReaderOn)
        } else {
            ReaderPark.unpark(surface)
            if (verifyPaint) verifyReaderPaint()
        }
    }

    private fun unparkRenderer(verifyPaint: Boolean = true) {
        setReaderMode(false, verifyPaint = verifyPaint)
    }

    private fun verifyReaderPaint() {
        readerSampleJob?.cancel()
        val view = renderer ?: return
        val url = _state.value.url
        val navigation = readerCache.navigationToken
        if (!isCurrentPaint(view, url, navigation)) return
        readerSampleJob = scope.launch {
            delay(900)
            if (!isCurrentPaint(view, url, navigation)) return@launch
            val verdict = watchPaint(url)
            if (!isCurrentPaint(view, url, navigation)) return@launch
            if (verdict.needsPaintRecovery()) recoverPaint(url)
            else if (verdict == PaintVerdict.Painted) paintWatchdog.onSample(url, verdict)
        }
    }

    private fun isCurrentPaint(view: WebView, url: String, navigation: Long): Boolean {
        val state = _state.value
        return renderer === view && view !== goneRenderer && !state.teardownRequested &&
            !pageLoading && state.pageReady && !state.readerMode &&
            state.url == url && readerCache.navigationToken == navigation
    }

    private fun PaintVerdict?.needsPaintRecovery(): Boolean =
        this == PaintVerdict.Stale || this == PaintVerdict.BlankWithDom

    internal var paintJsEvaluator: suspend (WebView, String) -> String = { view, script ->
        evaluate(view, script)
    }
    internal var paintCapture: suspend (WebView) -> BrowserShot? = { view ->
        runCatching { captureScreenshot(view, maxEdge = 480) }.getOrNull()
    }

    private suspend fun paintHasCanvas(view: WebView): Boolean {
        val raw = runCatching { paintJsEvaluator(view, PAINT_CANVAS_SCRIPT) }.getOrNull() ?: return false
        return BrowserElementRefs.unwrapJsResult(raw).trim() == "true"
    }

    internal suspend fun samplePaint(sampledUrl: String? = null): PaintVerdict? {
        val view = liveRenderer ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        val dom = paintJsEvaluator(view, "document.body?document.body.innerText.length:0")
            .trim().trim('"').toIntOrNull() ?: 0
        val hasCanvas = paintHasCanvas(view)
        val firstShot = paintCapture(view)
            ?: return PaintVerdict.Unknown
        val firstHash = runCatching { fileHash(firstShot.path) }.getOrNull()
        if (firstHash == null) {
            File(firstShot.path).delete()
            return PaintVerdict.Unknown
        }
        val startY = scrollY(view)
        var scrolledY = startY
        var secondHash = firstHash
        if (startY != null) {
            runCatching { paintJsEvaluator(view, "window.scrollBy(0,1)") }
            delay(80)
            scrolledY = scrollY(view) ?: startY
            try {
                // Capture at the scrolled offset before restoring scrollY so healthy pages
                // actually show shifted pixels instead of always matching firstShot.
                val secondShot = paintCapture(view)
                if (secondShot == null) {
                    File(firstShot.path).delete()
                    return PaintVerdict.Unknown
                }
                secondHash = runCatching { fileHash(secondShot.path) }.getOrNull().orEmpty()
                File(secondShot.path).delete()
            } finally {
                val delta = scrolledY - startY
                if (delta != 0) {
                    runCatching { paintJsEvaluator(view, "window.scrollBy(0,${-delta})") }
                }
            }
        }
        val bitmap = android.graphics.BitmapFactory.decodeFile(firstShot.path)
        if (bitmap == null) {
            File(firstShot.path).delete()
            return PaintVerdict.Unknown
        }
        return try {
            if (!hasCanvas && !sampledUrl.isNullOrBlank() &&
                PaintStaleness.isNavigationStale(lastPaintedFrame, NavigationFrame(sampledUrl, firstHash))) {
                return PaintVerdict.Stale
            }
            val scrolled = scrolledY
            if (!hasCanvas && startY != null && scrolled != null && scrolled != startY && secondHash.isNotEmpty() &&
                PaintStaleness.isStale(FrameProbe(startY, firstHash),
                    FrameProbe(scrolled, secondHash))) return PaintVerdict.Stale
            val left = bitmap.width / 8
            val right = bitmap.width - left
            val top = bitmap.height / 4
            val bottom = bitmap.height - bitmap.height / 8
            val sampleStartX = left.coerceAtLeast(0)
            val sampleStartY = top.coerceAtLeast(0)
            val cols = if (right > sampleStartX) (right - sampleStartX + 7) / 8 else 0
            val rows = if (bottom > sampleStartY) (bottom - sampleStartY + 7) / 8 else 0
            val pixels = IntArray(cols * rows)
            var total = 0
            var y = sampleStartY
            while (y < bottom) {
                var x = sampleStartX
                while (x < right) {
                    pixels[total++] = bitmap.getPixel(x, y)
                    x += 8
                }
                y += 8
            }
            val sampledPixels = if (total == pixels.size) pixels else pixels.copyOf(total)
            val verdict = PaintVerdict.classifyPixels(dom, sampledPixels, hasCanvas)
            if (verdict == PaintVerdict.Painted && !sampledUrl.isNullOrBlank()) {
                lastPaintedFrame = NavigationFrame(sampledUrl, firstHash)
            }
            verdict
        } finally {
            bitmap.recycle()
            File(firstShot.path).delete()
        }
    }

    private suspend fun scrollY(view: WebView): Int? =
        runCatching { BrowserJsParsers.parseScrollYValue(paintJsEvaluator(view, "window.scrollY")) }.getOrNull()

    private fun fileHash(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        File(path).inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private suspend fun watchPaint(url: String): PaintVerdict = try {
        samplePaint(url) ?: PaintVerdict.Unknown
    } catch (failure: BrowserFailure) {
        if (failure.code == "browser_eval_timeout") PaintVerdict.Stale else PaintVerdict.Unknown
    }

    private fun recoverPaint(url: String) {
        if (paintRecoveryJob?.isActive == true) return
        val view = renderer ?: return
        val navigation = readerCache.navigationToken
        paintRecoveryJob = scope.launch {
            if (!isCurrentPaint(view, url, navigation)) return@launch
            view.onResume()
            view.visibility = android.view.View.VISIBLE
            view.invalidate()
            // A JS-heavy page may still be hydrating after onPageFinished.
            delay(1_500)
            if (!isCurrentPaint(view, url, navigation)) return@launch
            val verdict = watchPaint(url)
            if (!isCurrentPaint(view, url, navigation)) return@launch
            paintWatchdog.onPageFinished(url)
            when (paintWatchdog.onSample(url, verdict)) {
                PaintWatchdog.Directive.Restart -> if (prepareRestart()) {
                    requestRendererTeardown()
                    return@launch
                }
                PaintWatchdog.Directive.Stop -> Unit
                else -> return@launch
            }
            _state.update { it.copy(error = PAINT_WATCHDOG_ERROR, errorRetry = true) }
            repeat(3) {
                delay(2_000)
                if (!isCurrentPaint(view, url, navigation) || _state.value.error != PAINT_WATCHDOG_ERROR) return@launch
                val next = watchPaint(url)
                if (!isCurrentPaint(view, url, navigation)) return@launch
                if (shouldClearPaintError(_state.value, url, next)) {
                    paintWatchdog.onSample(url, next)
                    _state.update { it.copy(error = null, errorRetry = false) }
                    return@launch
                }
            }
        }
    }

    private fun armPaintWatchdog(url: String) {
        if (!_state.value.visible || _state.value.readerMode) return
        if (paintWatchdog.onPageFinished(url) != PaintWatchdog.Directive.Arm) return
        paintWatchdogJob?.cancel()
        val view = renderer ?: return
        val navigation = readerCache.navigationToken
        paintWatchdogJob = scope.launch {
            delay(1_500)
            if (!_state.value.visible || !isCurrentPaint(view, url, navigation)) return@launch
            val verdict = watchPaint(url)
            if (!isCurrentPaint(view, url, navigation)) return@launch
            if (verdict == PaintVerdict.Painted || verdict == PaintVerdict.Unknown) {
                paintWatchdog.onSample(url, verdict)
            } else recoverPaint(url)
        }
    }

    fun showError(failure: BrowserFailure) {
        val copy = browserNoticeCopy(failure.code, failure.message)
        _state.update { it.copy(error = copy.text, errorRetry = copy.retry) }
    }

    fun dismissError() {
        _state.update { it.copy(error = null, errorRetry = false) }
    }

    private fun renderedHtmlScript(visibleOnly: Boolean): String {
        if (!visibleOnly || !_state.value.allowJs) return "document.documentElement.outerHTML"
        return """
            (function(){
              var marked=[];
              try{
                var nodes=document.body?document.body.querySelectorAll('*'):[];
                for(var i=0;i<nodes.length;i++){
                  var el=nodes[i]; var cs=getComputedStyle(el);
                  if(cs.display==='none'||cs.visibility==='hidden'||cs.visibility==='collapse'||
                    parseFloat(cs.opacity)===0||el.hasAttribute('hidden')||
                    el.getAttribute('aria-hidden')==='true'){
                    el.setAttribute('data-rivet-hidden','1'); marked.push(el);
                  }
                }
                return document.documentElement.outerHTML;
              } finally {
                for(var j=0;j<marked.length;j++) marked[j].removeAttribute('data-rivet-hidden');
              }
            })()
        """.trimIndent()
    }

    private fun navigateReader() {
        readerDirty = true
        readerCache.navigate()
        elementRefs = emptyList()
    }

    private suspend fun renderedReaderDocument(visibleOnly: Boolean): ReaderDocument =
        readerCache.cached(visibleOnly)?.takeIf { !readerDirty && it.url == activeUrl }
            ?: readRenderedDocument(visibleOnly)

    private suspend fun refreshElementRefs(view: WebView) {
        val navigation = readerCache.navigationToken
        val raw = evaluate(view, """
            JSON.stringify([].slice.call(document.querySelectorAll(
              'a,button,input,[role=button]')).slice(0,40).map(function(e){
              return {label:(e.innerText||e.value||e.getAttribute('aria-label')||'').trim(),tag:(e.tagName||'').toLowerCase()};
            }))
        """.trimIndent())
        if (view === liveRenderer && navigation == readerCache.navigationToken) {
            elementRefs = BrowserElementRefs.fromJson(raw)
        }
    }

    private suspend fun readRenderedDocument(visibleOnly: Boolean = true): ReaderDocument {
        val token = readerCache.navigationToken
        val restored = restoredNavigation == token
        if (restored) restoredNavigation = null
        val page = recoveryPage() ?: throw changedDuringRecovery()
        try {
            return extractRenderedDocument(visibleOnly)
        } catch (failure: BrowserFailure) {
            if (failure.code != "browser_empty") throw failure
        }
        // onPageFinished can precede the first usable DOM on a JS-heavy page.
        delay(650)
        requireCurrentAction()
        if (page != recoveryPage() || token != readerCache.navigationToken || unsafeNavigation) throw changedDuringRecovery()
        if (restored) requireReadOwner(page)
        return extractRenderedDocument(visibleOnly).also {
            if (page != recoveryPage() || token != readerCache.navigationToken) throw changedDuringRecovery()
            if (restored) requireReadOwner(page)
        }
    }

    private suspend fun extractRenderedDocument(visibleOnly: Boolean): ReaderDocument {
        val token = readerCache.navigationToken
        val view = liveRenderer ?: throw rendererFailure ?: BrowserFailure("browser_renderer_unavailable",
            "Open the visual browser so the page renderer can start.")
        val pageUrl = withContext(Dispatchers.Main.immediate) { requireRenderer(view); view.url ?: activeUrl }
        val rawHtml = evalScript(view, renderedHtmlScript(visibleOnly))
        val html = runCatching { org.json.JSONTokener(rawHtml).nextValue() as? String }
            .getOrNull().orEmpty()
        val document = if (html.length in 80..2_000_000) {
            runCatching { ReaderExtractor.extract(html, pageUrl, visibleOnly) }
                .getOrNull()?.takeIf { it.text.isNotBlank() }?.copy(needsRenderer = false)
        } else null
        val fallbackText = if (document == null) {
            val raw = evalScript(view, if (visibleOnly) "document.body.innerText" else "document.body.textContent")
            runCatching { org.json.JSONTokener(raw).nextValue() as? String }
                .getOrNull()?.trim().orEmpty()
        } else ""
        if (BrowserSearchPolicy.isCaptcha(pageUrl, html, fallbackText)) {
            throw BrowserSearchPolicy.captchaFailure(pageUrl)
        }
        val result = document ?: ReaderDocument(pageUrl, activeTitle.ifBlank { pageUrl },
            fallbackText, ReaderExtractor.chunk(fallbackText), needsRenderer = false)
        refreshElementRefs(view)
        if (result.text.isBlank()) {
            throw captchaUrlNow()?.let(BrowserSearchPolicy::captchaFailure)
                ?: BrowserFailure("browser_empty",
                    "This page has no readable text. If the page is still loading, retry browser_read after it finishes.")
        }
        if (!readerCache.record(token, result, visibleOnly)) {
            throw captchaUrlNow()?.let(BrowserSearchPolicy::captchaFailure)
                ?: BrowserFailure("browser_page_loading",
                    "The page changed while Rivet was reading it. Retry browser_read after the page finishes loading.")
        }
        readerDirty = false
        recordVisit(pageUrl, publish = false)
        return result
    }

    fun currentUrl(): String = _state.value.url

    internal fun handoffUrl(shown: BrowserUiState, chatCard: Boolean = false): String? {
        val current = _state.value
        if (current.activeWindowId != shown.activeWindowId ||
            (chatCard && current.watchSessionId != shown.watchSessionId)) return null
        val address = if (chatCard) current.chatPage?.url ?: shown.chatPage?.url else current.url
        if (address == current.url && current.rendererVisible && !current.readerMode && rendererFailure == null) {
            if (resetNativeHistoryOnFinish) return null
            // A history callback can lag the tap. Read the attached view on the UI thread.
            renderer?.takeUnless { it === forceDestroyed }?.let { return it.url }
        }
        return address
    }

    internal fun errorPageIdentity(): Pair<String, String> {
        textPage?.document?.let { return it.url to it.title }
        val state = _state.value
        val url = activeUrl.ifBlank { currentUrl() }
        val title = when (url) {
            state.url -> state.title
            activeUrl -> activeTitle
            else -> ""
        }
        return url to title
    }
    fun changeLine(beforeUrl: String, beforeTitle: String): String {
        val state = _state.value
        val url = if (state.url != beforeUrl) "URL ${state.url}" else "URL unchanged"
        val title = if (state.title != beforeTitle && state.title.isNotBlank()) "title ${state.title}" else ""
        return listOf(url, title).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun controlPage(view: WebView): BrowserUploadTarget? {
        val state = _state.value
        if (view !== renderer || rendererFailure != null || state.teardownRequested || state.readerMode ||
            textPage != null || !state.pageReady || pageLoading || !state.allowJs || state.modal != null ||
            view.url != activeUrl || view.url != state.url ||
            !BrowserGovernor.canOpenRenderer(budget.tier, interaction = true)) return null
        return try { uploads.target(activeUrl) } catch (_: BrowserFailure) { null }
    }

    private fun selectedRenderer(control: BrowserControl): WebView? =
        control.renderer.get()?.takeIf {
            !control.consumed && activeWindowId == control.windowId && controlPage(it) == control.page
        }

    internal suspend fun inspectControl(query: BrowserControlQuery, runId: String?): BrowserControl? =
        actionLock.withLock {
            requireNoPageModal()
            val view = ensureRenderer()
            loadForInteraction(view, activeUrl, waitForExistingLoad = true)
            withContext(Dispatchers.Main.immediate) {
                val page = controlPage(view) ?: return@withContext null
                if (runId != null && (runId != page.runId || !_state.value.agentRunActive)) return@withContext null
                val window = activeWindowId ?: return@withContext null
                val raw = evaluate(view, query.inspect(), dispatch = false)
                val target = BrowserJsParsers.parseClickTarget(raw)
                if (!target.found || controlPage(view) != page || activeWindowId != window) return@withContext null
                BrowserControl(view, page, window, query, target)
            }
        }

    internal suspend fun controlStillSelected(control: BrowserControl): Boolean =
        withContext(Dispatchers.Main.immediate) { selectedRenderer(control) != null }

    internal suspend fun matchesControl(control: BrowserControl): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val view = selectedRenderer(control) ?: return@withContext false
            val raw = evaluate(view, control.query.check(), dispatch = false)
            selectedRenderer(control) === view && BrowserJsParsers.parseClickTarget(raw) == control.target
        }

    internal suspend fun activateControl(control: BrowserControl): String = actionLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            fun changed(): Nothing = throw BrowserFailure("approval_changed",
                "The page or control changed. Nothing was sent. Check the page again.")
            if (!matchesControl(control)) changed()
            val script = control.query.activate()
            requireCurrentAction()
            val view = selectedRenderer(control) ?: changed()
            control.consumed = true
            markPageAction()
            val reply = CompletableDeferred<String>()
            var refused = false
            try {
                view.evaluateJavascript(script) { reply.complete(it.orEmpty()) }
                when (awaitScript(view, reply)) {
                    "true" -> Unit
                    "false" -> { refused = true; changed() }
                    else -> throw BrowserFailure("outcome_unknown",
                        "The browser didn't confirm the action. Check the page before trying again.")
                }
            } finally {
                // Only an explicit negative from the atomic check proves the click was skipped.
                if (!refused) markActionDispatched()
            }
            readerDirty = true
            recordVisit(view.url ?: activeUrl)
            _state.update { it.copy(title = view.title.orEmpty(), url = view.url ?: activeUrl,
                mode = BrowserMode.Renderer, rendererVisible = true) }
            """{"clicked":true}"""
        }
    }

    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int): String = actionLock.withLock {
        readerDirty = true
        requireNoPageModal()
        val view = ensureRenderer()
        loadForInteraction(view, activeUrl)
        val x1 = BrowserCoordinates.pixel(fromX, view.width)
        val y1 = BrowserCoordinates.pixel(fromY, view.height)
        val x2 = BrowserCoordinates.pixel(toX, view.width)
        val y2 = BrowserCoordinates.pixel(toY, view.height)
        dispatchSwipe(view, x1, y1, x2, y2)
        recordVisit(view.url ?: activeUrl)
        evaluate(view, "JSON.stringify({url:location.href,title:document.title,y:scrollY})")
    }

    private suspend fun dispatchSwipe(view: WebView, x1: Float, y1: Float, x2: Float, y2: Float) {
        withContext(Dispatchers.Main) {
            requireCurrentAction()
            requireRenderer(view)
            markPageAction()
            markActionDispatched()
            val down = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(down, down, android.view.MotionEvent.ACTION_DOWN,
                x1, y1, 0).also { view.dispatchTouchEvent(it); it.recycle() }
            for (step in 1..8) {
                val t = step / 8f
                android.view.MotionEvent.obtain(down, down + step * 12L,
                    android.view.MotionEvent.ACTION_MOVE,
                    x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, 0)
                    .also { view.dispatchTouchEvent(it); it.recycle() }
            }
            android.view.MotionEvent.obtain(down, down + 120L, android.view.MotionEvent.ACTION_UP,
                x2, y2, 0).also { view.dispatchTouchEvent(it); it.recycle() }
        }
    }

    suspend fun type(field: String, text: String): String = actionLock.withLock {
        readerDirty = true
        requireNoPageModal()
        val view = ensureRenderer()
        loadForInteraction(view, activeUrl)
        fun fieldError(clean: String) = runCatching {
            org.json.JSONObject(clean).optString("error")
        }.getOrNull()
        var raw = evaluate(view, BrowserFieldResolver.script(field, text, includeSelector = false), mutatesPage = true)
        var clean = BrowserElementRefs.unwrapJsResult(raw)
        if (fieldError(clean) == "not_found") {
            // Re-snapshot once so a stale ref or a page that finished rendering can resolve.
            refreshElementRefs(view)
            raw = evaluate(view, BrowserFieldResolver.script(field, text, includeSelector = true), mutatesPage = true)
            clean = BrowserElementRefs.unwrapJsResult(raw)
        }
        when (fieldError(clean)) {
            "sensitive" -> throw BrowserFailure("browser_sensitive_field",
                BrowserFormSafety.refusal(BrowserFormField(name = field, type = "password"))
                    ?: "Rivet will not type into this field.")
            "not_found" -> throw BrowserFailure("browser_target", "Rivet couldn't find that field.")
        }
        recordVisit(view.url ?: activeUrl)
        clean
    }

    suspend fun scroll(direction: String, amount: Int = 1): String = actionLock.withLock {
        if (direction.lowercase() !in setOf("up", "down")) {
            throw BrowserFailure("invalid_arguments", "direction must be up or down.")
        }
        if (amount !in 1..5) throw BrowserFailure("invalid_arguments", "amount must be 1..5.")
        readerDirty = true
        requireNoPageModal()
        val view = ensureRenderer()
        loadForInteraction(view, activeUrl)
        val dy = if (direction.lowercase() == "up") -amount else amount
        val raw = evaluate(view, "window.scrollBy(0, $dy * window.innerHeight); JSON.stringify({y:window.scrollY})",
            mutatesPage = true)
        _state.update { it.copy(mode = BrowserMode.Renderer, rendererVisible = true) }
        raw
    }

    suspend fun back(): String = back(userInitiated = false)

    suspend fun back(userInitiated: Boolean): String = actionLock.withLock {
        readerDirty = true
        traverseHistory(back = true, userInitiated = userInitiated)
    }

    suspend fun forward(): String = forward(userInitiated = true)

    suspend fun forward(userInitiated: Boolean): String = actionLock.withLock {
        traverseHistory(back = false, userInitiated = userInitiated)
    }

    private suspend fun traverseHistory(back: Boolean, userInitiated: Boolean): String =
        withContext(Dispatchers.Main) {
            unreportedDeath.getAndSet(null)?.let { throw it }
            val unavailable = if (back) BrowserFailure("browser_no_back", "There is no previous page in this window.")
                else BrowserFailure("browser_no_forward", "There is no forward page in this window.")
            val view = renderer?.takeUnless { _state.value.teardownRequested || resetNativeHistoryOnFinish }
                ?: throw unavailable
            if (back && !view.canGoBack() || !back && !view.canGoForward()) throw unavailable
            if (renderer !== view || _state.value.teardownRequested || resetNativeHistoryOnFinish) throw unavailable

            pausePaintRecovery()
            unparkRenderer(verifyPaint = false)
            historyView = view
            markPageAction()
            val ready = CompletableDeferred<Unit>()
            pageFinished = ready
            try {
                requireCurrentAction()
                requireRenderer(view)
                markActionDispatched()
                if (back) view.goBack() else view.goForward()
                withTimeoutOrNull(3_000) { awaitReply(view, ready) } ?: throw BrowserFailure(
                    "browser_timeout", "History navigation did not finish in 3s. Check the page before trying again.")
                activeUrl
            } finally {
                finishNavigationWait(view, ready)
                if (historyView === view) historyView = null
            }
        }

    private fun pausePaintRecovery() {
        cancelRecovery()
        paintRecoveryJob?.cancel()
        paintWatchdogJob?.cancel()
    }

    /** Thin chrome action: reload the live page without changing its history. */
    suspend fun reload(): String = actionLock.withLock {
        readerDirty = true
        historyView = null
        val target = activeUrl.ifBlank { _state.value.url }
        if (target.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        val view = ensureRenderer(showWatch = false, agentAction = false)
        // After idle teardown ensureRenderer attaches a fresh blank view; load that
        // document once instead of calling reload() on a page it never loaded.
        if (view.url != target || pageLoading) {
            loadForInteraction(view, target, waitForExistingLoad = true, hardReload = true)
            return@withLock activeUrl
        }
        _state.update { it.copy(pageReady = false) }
        val ready = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main.immediate) {
            requireCurrentAction()
            requireRenderer(view)
            pageFinished = ready
            try {
                markPageAction()
                markActionDispatched()
                startedLocation = view.url
                pageLoading = true
                runCatching { view.clearCache(true) }
                runCatching { view.settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE }
                navigateReader()
                view.reload()
                withTimeoutOrNull(30_000) { awaitReply(view, ready) }
                    ?: throw BrowserFailure("browser_timeout",
                        "The page did not finish loading in 30s. Try reader mode or check the server.")
            } finally {
                finishNavigationWait(view, ready)
            }
        }
        if (!BrowserAuthGuard.isLoopback(target)) {
            runCatching { view.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT }
        }
        val probe = if (!_state.value.allowJs) null else runCatching {
            BrowserPageProbeParser.parse(evaluate(view, BrowserPageScripts.probe, dispatch = false))
        }.getOrNull()
        if (probe != null) {
            lastPageProbe = probe
            probe.shader?.let(shaderTracker::update)
            probe.staleModuleWarning?.let { warning ->
                _state.update { it.copy(notice = warning) }
            }
        }
        activeUrl
    }

    suspend fun screenshot(runId: String? = null, frames: Int = 0,
                           savePath: String? = null): BrowserShot = withReadLock(runId) {
        val before = recoveryPage() ?: throw BrowserFailure("browser_not_open", "Open a page first.")
        val restart = currentRestart() ?: try {
            return@withReadLock captureCurrentDocument(before, frames = frames, savePath = savePath)
        } catch (failure: BrowserFailure) {
            if (failure.code !in setOf("browser_renderer_died", "browser_renderer_lost")) throw failure
            currentRestart()?.takeIf { it.page == before } ?: throw failure
        }
        requireReadOwner(restart.page)
        restartRenderer(restart)
        captureCurrentDocument(restart.page, recovered = true, frames = frames, savePath = savePath)
    }

    private suspend fun capturePageProbe(view: WebView): BrowserPageProbe? {
        if (!_state.value.allowJs) return null
        val parsed = runCatching {
            BrowserPageProbeParser.parse(evaluate(view, BrowserPageScripts.probe, dispatch = false))
        }.getOrNull() ?: return null
        if (view === liveRenderer) {
            lastPageProbe = parsed
            parsed.shader?.let(shaderTracker::update)
        }
        return parsed
    }

    private suspend fun stepFrames(view: WebView, frames: Int): FrameStepOutcome {
        if (frames <= 0) return FrameStepOutcome(0, 0, true)
        val requested = frames.coerceIn(0, 120)
        runCatching { evaluate(view, BrowserPageScripts.stepFrames(requested), dispatch = false) }
        val timeout = minOf(frameStepTimeoutMs.coerceAtLeast(1L),
            (requested * 250L + 500L).coerceAtLeast(500L))
        val started = SystemClock.elapsedRealtime()
        var completed = 0
        while (true) {
            val raw = runCatching {
                evaluate(view, BrowserPageScripts.stepState, dispatch = false)
            }.getOrNull()
            val state = raw?.let(BrowserFrameStepParser::parse)
            if (state != null) {
                completed = state.first.coerceIn(0, requested)
                if (state.second || completed >= requested) {
                    return FrameStepOutcome(requested, completed, true)
                }
            }
            if (SystemClock.elapsedRealtime() - started >= timeout) {
                return FrameStepOutcome(requested, completed, false)
            }
            delay(16L)
        }
    }

    private suspend fun captureCanvases(view: WebView): BrowserCanvasCapture? {
        val firstRaw = runCatching {
            evaluate(view, BrowserPageScripts.canvasCapture, dispatch = false)
        }.getOrNull() ?: return null
        val firstClean = BrowserElementRefs.unwrapJsResult(firstRaw)
        if (firstClean != "scheduled") return BrowserCanvasCaptureParser.parse(firstClean)
        val deadline = SystemClock.elapsedRealtime() + canvasCaptureTimeoutMs.coerceAtLeast(1L)
        while (SystemClock.elapsedRealtime() < deadline) {
            delay(16L)
            val raw = runCatching {
                evaluate(view, BrowserPageScripts.canvasPoll, dispatch = false)
            }.getOrNull() ?: continue
            val clean = BrowserElementRefs.unwrapJsResult(raw)
            if (clean.isNotEmpty() && clean != "null") {
                BrowserCanvasCaptureParser.parse(clean)?.let { return it }
            }
        }
        val direct = runCatching {
            evaluate(view, BrowserPageScripts.canvasDirect, dispatch = false)
        }.getOrNull() ?: return null
        return BrowserCanvasCaptureParser.parse(direct)
    }

    private suspend fun saveProjectShot(shot: BrowserShot, savePath: String): BrowserShot {
        val saver = shotSaver ?: throw BrowserFailure("browser_save_unavailable",
            "Open a project to save browser captures.")
        val bytes = runCatching { File(shot.path).readBytes() }.getOrNull()
            ?: throw BrowserFailure("browser_save_failed", "The capture file could not be read.")
        val saved = try {
            saver(savePath, bytes)
        } catch (e: ActionNoLongerAuthorized) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw BrowserFailure("browser_save_failed",
                "The capture was taken but couldn't be saved to the project.")
        }
        return shot.copy(projectPath = saved)
    }

    private suspend fun captureCurrentDocument(page: RecoveryPage, recovered: Boolean = false,
                                                frames: Int = 0, savePath: String? = null): BrowserShot =
        withContext(Dispatchers.Main.immediate) {
            if (!BrowserGovernor.canTakeScreenshot(budget.tier)) {
                throw BrowserFailure("browser_screenshot_blocked",
                    "Screenshots are paused in the ${budget.tier.name.lowercase()} tier.")
            }
            val view = liveRenderer ?: throw rendererFailure ?: BrowserFailure("browser_not_open", "Open the page first.")
            awaitDocument(view)
            val navigation = readerCache.navigationToken
            suspend fun checkDocument() {
                requireCurrentAction()
                requireRenderer(view)
                if (page != recoveryPage() || navigation != readerCache.navigationToken || pageLoading ||
                    !_state.value.pageReady || view.url != activeUrl) throw changedDuringRecovery()
                if (recovered || restoredNavigation == navigation) requireReadOwner(page)
            }
            checkDocument()
            awaitLaidOut(view)
            if (view !== headlessRenderer) {
                val frame = CompletableDeferred<Unit>()
                view.postVisualStateCallback(navigation, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { frame.complete(Unit) }
                })
                withTimeoutOrNull(4_000) { awaitReply(view, frame) }
                    ?: throw BrowserFailure("browser_page_loading", "The page has not drawn yet. Retry the screenshot after it finishes.")
            }
            checkDocument()
            var probe = capturePageProbe(view)
            var step = FrameStepOutcome(frames.coerceIn(0, 120), 0, true)
            if (frames > 0) {
                step = stepFrames(view, frames)
                checkDocument()
                if (view !== headlessRenderer) {
                    val frame = CompletableDeferred<Unit>()
                    view.postVisualStateCallback(navigation, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) { frame.complete(Unit) }
                    })
                    withTimeoutOrNull(4_000) { awaitReply(view, frame) }
                        ?: throw BrowserFailure("browser_page_loading",
                            "The page has not drawn yet. Retry the screenshot after it finishes.")
                }
                checkDocument()
                probe = capturePageProbe(view) ?: probe
            }
            val capture = if (probe == null || probe.hasCanvas != false || (probe.canvasCount ?: 0) > 0) {
                captureCanvases(view)
            } else null
            val savePng = savePath?.lowercase()?.endsWith(".png") == true
            val frozen = !step.completed || probe?.frozenNow() == true
            val rawShot = captureScreenshot(view, check = ::checkDocument, canvasCapture = capture,
                probe = probe, framesRequested = step.requested, framesRendered = step.rendered,
                frozen = frozen, savePng = savePng)
            val shot = if (savePath != null) saveProjectShot(rawShot, savePath) else rawShot
            _state.update { it.copy(visualScreenshot = shot.path, watchVisible = true) }
            shot
        }

    internal fun onHumanPageInput(view: WebView) {
        if (view !== liveRenderer) return
        humanInput.incrementAndGet()
        humanEditedPage = true
    }

    /** Attaches the host-owned WebView. Called on the main thread. */
    fun attach(view: WebView) {
        if (renderer !== view) {
            historyView = null
            resetNativeHistoryOnFinish = false
        }
        if (renderer === view) return
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        val oldHeadless = renderer?.takeIf { it === headlessRenderer }
        uploads.invalidate(BrowserUploads.pageChanged())
        if (BrowserAttachPolicy.onAttach(renderer != null) == BrowserAttachAction.ReleaseFieldOnly) {
            android.util.Log.w("BrowserHost",
                "Replacing a renderer field; the old view's onRelease owns cleanup")
        }
        val previousTeardown = teardown.prepareAttach()
        teardownWatchdog?.cancel()
        teardownWatchdog = null
        forceDestroyed = null
        if (previousTeardown != RendererTeardown.State.Live &&
            previousTeardown != RendererTeardown.State.Destroyed) {
            android.util.Log.w("BrowserHost",
                "New renderer attach superseded pending teardown state=$previousTeardown")
            _state.update { it.copy(teardownRequested = false) }
        }
        rendererEnded.complete(BrowserFailure("browser_renderer_lost", "The browser changed page views. Try again."))
        rendererEnded = CompletableDeferred()
        resolvePageModal()
        releasedRenderer = null
        readerDirty = true
        renderer = view
        (view as? BrowserWebView)?.onHumanInput = { onHumanPageInput(it) }
        unsafeNavigation = false
        requestedGet = null
        mainGet = null
        humanEditedPage = false
        viewportY = null
        view.setOnTouchListener { target, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                onHumanPageInput(view)
                if (!target.hasFocus()) target.requestFocus()
            }
            false
        }
        view.setOnKeyListener { _, _, event ->
            if (event.action == android.view.KeyEvent.ACTION_DOWN) onHumanPageInput(view)
            false
        }
        view.setOnScrollChangeListener { source, _, y, _, _ ->
            if (source === renderer && source !== goneRenderer && !pageLoading &&
                _state.value.pageReady && !_state.value.teardownRequested) viewportY = y.coerceAtLeast(0)
        }
        recordRenderProcess(view)
        baselineAvailMem = availableMemBytes() ?: 0L
        baselineJob?.cancel()
        baselineJob = scope.launch(Dispatchers.Default) {
            baselineOwnPss = runCatching { memoryProbe.sample().ownPssBytes }.getOrDefault(0L)
        }
        view.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
        configure(view)
        if (_state.value.allowJs) {
            val supported = runCatching {
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            }.getOrDefault(false)
            if (supported && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val fingerprint = BrowserFingerprint.script(app, _state.value.desktopMode)
                runCatching { WebViewCompat.addDocumentStartJavaScript(view, fingerprint, setOf("*")) }
                runCatching { WebViewCompat.addDocumentStartJavaScript(view, BrowserPageScripts.hook, setOf("*")) }
            }
        }
        view.webChromeClient = chromeClientFor(view)
        view.webViewClient = clientFor(view)
        view.setDownloadListener { url, _, contentDisposition, mime, contentLength ->
            if (view === liveRenderer) onDownloadRequested(url, contentDisposition, mime, contentLength)
        }
        rendererFailure = null
        _state.update { it.copy(rendererVisible = true, chatBrowserError = null, chatBrowserRetryUrl = null) }
        rendererReady?.complete(view)
        lastRendererStart = System.currentTimeMillis()
        lastActivityAt = System.currentTimeMillis()
        periodic?.cancel()
        periodic = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(if (_state.value.visible) 3_000L else 5_000L)
                sampleAndRefreshBudget()
                if (_state.value.visible) lastActivityAt = System.currentTimeMillis()
            }
        }
        if (oldHeadless != null && oldHeadless !== view) {
            headlessRenderer = null
            scope.launch(Dispatchers.Main.immediate) {
                if (renderer !== oldHeadless) onRendererReleased(oldHeadless) { releaseRenderer(oldHeadless) }
            }
        }
    }

    internal suspend fun sampleAndRefreshBudget() {
        baselineJob?.join()
        val sample = withContext(Dispatchers.Default) { memoryProbe.sample() }
        val ownGrowth = if (baselineOwnPss > 0L) {
            memoryProbe.browserGrowthBytes(baselineOwnPss, sample)
        } else {
            sample.rendererPssBytes ?: 0L
        }
        withContext(Dispatchers.Main.immediate) {
            refreshBudget(ownGrowthBytes = ownGrowth)
        }
    }

    private fun schedulePostLoadBudgetChecks() {
        postLoadBudgetJob?.cancel()
        postLoadBudgetJob = scope.launch {
            // Sample immediately on page finish, then at 1.5s and 3.0s so heavy decode/JS
            // growth surfaces within the ~5s bar rather than waiting for a 5s poll tick.
            sampleAndRefreshBudget()
            delay(1_500L)
            sampleAndRefreshBudget()
            delay(1_500L)
            sampleAndRefreshBudget()
        }
    }

    fun detach(view: WebView?) {
        if (view != null && renderer !== view) return
        requestRendererTeardown()
    }

    fun setAllowJs(enabled: Boolean) {
        prefs.edit().putBoolean("allow_js", enabled).apply()
        _state.update { it.copy(allowJs = enabled) }
        liveRenderer?.let { view ->
            view.settings.javaScriptEnabled = enabled
            if (enabled) installPageHook(view)
        }
    }

    fun setBlockThirdParty(enabled: Boolean) {
        prefs.edit().putBoolean("block_third_party", enabled).apply()
        _state.update { it.copy(blockThirdParty = enabled) }
        liveRenderer?.let { CookieManager.getInstance().setAcceptThirdPartyCookies(it, !enabled) }
    }

    fun setDesktopMode(enabled: Boolean) {
        prefs.edit().putBoolean("desktop", enabled).apply()
        _state.update { it.copy(desktopMode = enabled) }
        val ua = BrowserFingerprint.visualUserAgent(app, enabled)
        liveRenderer?.settings?.useWideViewPort = enabled
        liveRenderer?.settings?.loadWithOverviewMode = enabled
        liveRenderer?.settings?.userAgentString = ua
        liveRenderer?.evaluateJavascript(BrowserFingerprint.script(app, enabled, ua), null)
    }

    fun setFullPage(enabled: Boolean) {
        _state.update { it.copy(fullPage = enabled) }
    }

    fun console(level: String, sinceId: Long, limit: Int, clear: Boolean): BrowserConsoleSnapshot {
        val live = _state.value.url.ifBlank { activeUrl }
        return BrowserConsoleSnapshot(
            result = consoleBuffer.query(level, sinceId, limit, clear),
            rendererAlive = renderer != null && !_state.value.teardownRequested,
            url = live,
            shader = shaderTracker.snapshot(),
            page = pageGeneration,
        )
    }

    /**
     * A dialog is held open until reset (or an explicit resolution) clears it. Returning
     * true tells WebView that this client owns the dialog; never cancel it here, because
     * that would silently dismiss the page's alert before the agent can report the block.
     */
    private fun beginPageModal(kind: BrowserModalKind, message: String, result: JsResult) {
        val state = BrowserModalState(kind,
            message.trim().replace(Regex("\\s+"), " ").take(200))
        pendingModal = PendingModal(state, result)
        _state.update { it.copy(modal = state) }
    }

    /** Clears the modal state and resolves the held JsResult. Reset calls this on the way out. */
    internal fun resolvePageModal(confirm: Boolean = false, promptValue: String? = null) {
        val pending = pendingModal
        pendingModal = null
        _state.update { it.copy(modal = null) }
        if (pending == null) return
        runCatching {
            val result = pending.result
            when {
                result is JsPromptResult -> if (confirm) result.confirm(promptValue.orEmpty()) else result.cancel()
                confirm -> result.confirm()
                else -> result.cancel()
            }
        }
    }

    private fun pageModalFailure(): BrowserFailure? {
        val modal = _state.value.modal ?: return null
        val detail = modal.message.trim().replace(Regex("\\s+"), " ").take(160)
            .let { if (it.isEmpty()) "" else " (\"$it\")" }
        return BrowserFailure("page_modal_blocked",
            "page_modal_blocked: a JavaScript ${modal.kind.name.lowercase()} dialog$detail is blocking the page. " +
                "Call browser_reset(reopen=true) to clear it; key, click, type, scroll, swipe, and eval actions are refused while it is open.")
    }

    private fun requireNoPageModal() {
        pageModalFailure()?.let { throw it }
    }

    private data class PendingModal(val state: BrowserModalState, val result: JsResult)

    internal suspend fun uploadTarget(runId: String): BrowserUploadTarget = withContext(Dispatchers.Main.immediate) {
        currentUploadTarget(runId)
    }

    internal suspend fun uploadTargetStillSelected(target: BrowserUploadTarget): Boolean =
        withContext(Dispatchers.Main.immediate) {
            try { currentUploadTarget(target.runId) == target }
            catch (_: BrowserFailure) { false }
        }

    private fun currentUploadTarget(runId: String?): BrowserUploadTarget {
        if (runId == null || !uploads.owns(runId)) throw BrowserUploads.pageChanged()
        val state = _state.value
        requireNoPageModal()
        val view = renderer
        if (!state.agentRunActive || view == null || !state.pageReady || state.teardownRequested ||
            state.readerMode || textPage != null || pageLoading || !state.allowJs) {
            throw BrowserFailure("browser_upload_page", "Open the upload page in visual mode with JavaScript enabled first.")
        }
        requireRenderer(view)
        return uploads.target(view.url.orEmpty()).takeIf { it.runId == runId } ?: throw BrowserUploads.pageChanged()
    }

    internal suspend fun upload(target: BrowserUploadTarget, selector: String, files: List<BrowserUploadFile>,
                                onHandoff: () -> Unit = {}): List<BrowserUploadFile> = actionLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (selector.isBlank() || selector.length > 1024) throw BrowserFailure("invalid_arguments",
                "Use a file input selector of 1 to 1024 characters.")
            requireCurrentAction()
            if (currentUploadTarget(target.runId) != target) throw BrowserUploads.pageChanged()
            val view = checkNotNull(renderer)
            _state.update { it.copy(agentRendererUse = true) }
            var pending: BrowserUploads.Pending? = null
            withTimeoutOrNull(BrowserUploads.TIMEOUT_MS) {
                val job = checkNotNull(coroutineContext[Job])
                // WebView calls its chooser outside this coroutine; carry only its live action context.
                val actionContext = actionDispatchContext()
                val p = uploads.stage(target, files, { job.isActive }, {
                    job.isActive && withContext(actionContext) { actionIsCurrent() }
                }, onHandoff)
                pending = p
                try {
                    val raw = evalScript(view, BrowserUploadInput.arm(target, selector, p.marker))
                    BrowserUploadInput.parse(raw).check(p.files)
                    requireCurrentAction()
                    if (currentUploadTarget(target.runId) != target) throw BrowserUploads.pageChanged()
                    if (!p.reply.isCompleted) {
                        markPageAction()
                        uploads.dispatch(p)
                        BrowserUploadInput.activate(view)
                    }
                    p.reply.await().also { readerDirty = true }
                } finally {
                    uploads.forget(p)
                    if (renderer === view && !_state.value.teardownRequested) {
                        runCatching { BrowserUploadInput.disarm(view, p.marker) }
                    }
                }
            } ?: pending?.outcomeAtTimeout() ?: throw BrowserUploads.expired()
        }
    }

    private fun showFileChooser(view: WebView, callback: android.webkit.ValueCallback<Array<Uri>>,
                                params: WebChromeClient.FileChooserParams): Boolean {
        val state = _state.value
        if (view !== renderer || state.teardownRequested) {
            callback.onReceiveValue(null)
            return true
        }
        val live = runCatching { uploads.target(view.url.orEmpty()) }.getOrNull()
        val pendingChooser = uploads.pendingForChooser()
        val user = state.visible && pendingChooser == null
        val spec = UploadInput(params.mode, params.isCaptureEnabled, params.acceptTypes.orEmpty().toList())
        if (!user) {
            val pending = uploads.pendingForChooser()
            if (pending == null) callback.onReceiveValue(null)
            else scope.launch {
                val allowed = try { pending.actionAllowed() }
                catch (e: CancellationException) {
                    uploads.agentChooser(pending, null, spec, false, callback::onReceiveValue)
                    throw e
                } catch (_: Exception) { false }
                val current = _state.value
                val here = if (view === renderer && !current.teardownRequested && current.agentRunActive) {
                    runCatching { uploads.target(view.url.orEmpty()) }.getOrNull()
                } else null
                uploads.agentChooser(pending, here, spec, allowed, callback::onReceiveValue)
            }
            return true
        }
        if (uploads.chooser(live, user, spec, callback::onReceiveValue)) return true
        if (live == null || spec.capture || spec.mode !in setOf(WebChromeClient.FileChooserParams.MODE_OPEN,
                WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)) {
            _state.update { it.copy(notice = "This browser can pick files, not capture media or open folders.") }
            callback.onReceiveValue(null)
            return true
        }
        val document = uploads.documentId
        val launched = userFilePicker?.invoke(spec) { selection ->
            val here = renderer === view && !_state.value.teardownRequested &&
                uploads.documentId == document && view.url == live.url
            callback.onReceiveValue(selection.takeIf { here })
        } == true
        if (!launched) {
            _state.update { it.copy(notice = "The file picker could not open.") }
            callback.onReceiveValue(null)
        }
        return true
    }

    private fun chromeClientFor(view: WebView): WebChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(webView: WebView, callback: android.webkit.ValueCallback<Array<Uri>>,
                                       params: FileChooserParams): Boolean = showFileChooser(webView, callback, params)

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            if (view !== liveRenderer) { result.cancel(); return true }
            beginPageModal(BrowserModalKind.Alert, message.orEmpty(), result)
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            if (view !== liveRenderer) { result.cancel(); return true }
            beginPageModal(BrowserModalKind.Confirm, message.orEmpty(), result)
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?,
            defaultValue: String?, result: JsPromptResult): Boolean {
            if (view !== liveRenderer) { result.cancel(); return true }
            beginPageModal(BrowserModalKind.Prompt, message.orEmpty(), result)
            return true
        }

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (view !== liveRenderer) return false
            val text = message.message().orEmpty()
            val source = message.sourceId().orEmpty()
            if (BrowserConsoleRules.isFaviconNoise(text, source)) return false
            val rawLevel = when (message.messageLevel()) {
                ConsoleMessage.MessageLevel.ERROR -> BrowserConsoleLevel.Error
                ConsoleMessage.MessageLevel.WARNING -> BrowserConsoleLevel.Warn
                ConsoleMessage.MessageLevel.LOG -> BrowserConsoleLevel.Log
                ConsoleMessage.MessageLevel.TIP -> BrowserConsoleLevel.Info
                ConsoleMessage.MessageLevel.DEBUG -> BrowserConsoleLevel.Debug
                else -> BrowserConsoleLevel.Log
            }
            val level = BrowserConsoleRules.effectiveLevel(rawLevel, text)
            if (level == BrowserConsoleLevel.Error && BrowserConsoleRules.isWebGlError(text)) {
                shaderTracker.noteConsole(text)
            }
            consoleBuffer.add(level, source, message.lineNumber(), text, view.url.orEmpty())
            return false
        }
    }

    private fun resetPageDiagnostics() {
        consoleBuffer.clear()
        shaderTracker.reset()
        lastPageProbe = null
        pageGeneration++
    }

    private fun installPageHook(view: WebView) {
        if (!_state.value.allowJs) return
        view.evaluateJavascript(BrowserFingerprint.script(app, _state.value.desktopMode), null)
        view.evaluateJavascript(BrowserPageScripts.hook, null)
    }

    /** Saves the old project, drops transient browser state, and loads the new project. */
    fun bindProject(key: String) {
        val nextKey = key.ifBlank { "unbound" }
        if (nextKey == projectKey) return
        tabLoadJob?.cancel()
        tabLoadJob = null
        retireBrowserUse()
        historyView = null
        saveActiveSnapshot()
        requestRendererTeardown()
        paintRecoveryJob?.cancel(); paintRecoveryJob = null
        readerSampleJob?.cancel(); readerSampleJob = null
        resetPageDiagnostics()
        readerDirty = true
        readerCache.invalidate()
        textPage = null
        elementRefs = emptyList()
        trail.clear()
        pendingSnapshotRestore = null
        rotationScroll.clear()
        lastPaintedFrame = null
        cancelRecovery()
        pageLoading = false
        activeUrl = ""
        activeTitle = ""
        activeWindowId = null
        windows.clear()
        projectKey = nextKey
        shotStore = BrowserShotStore(app.filesDir, nextKey)
        snapshots = snapshotStoreFor(nextKey)
        snapshots.loadAll().forEach { windows[it.id] = it }
        val restored = snapshots.activeWindow()?.let(windows::get) ?: windows.values.firstOrNull()
        activeWindowId = restored?.id
        activeUrl = restored?.currentUrl.orEmpty().takeUnless(BrowserUrlPolicy::isBlankTab).orEmpty()
        activeTitle = restored?.title.orEmpty()
        _state.update {
            it.copy(activeWindowId = activeWindowId, windows = windowSummaries(), domains = emptyList(),
                url = activeUrl, title = activeTitle, readerText = "", readerMode = false,
                chunkIndex = 0, chunkCount = 0, chunkAnchor = "",
                rendererVisible = false, pageReady = false, visualScreenshot = null,
                watchVisible = false, chatPage = null, chatBrowserWorking = false,
                )
        }
    }

    private fun snapshotStoreFor(key: String): BrowserSnapshotStore {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return BrowserSnapshotStore(File(app.filesDir, "browser-snapshots/${digest.take(24)}"))
    }

    fun clearBrowserData() {
        tabLoadJob?.cancel()
        tabLoadJob = null
        retireBrowserUse()
        cancelRecovery()
        paintWatchdog.reset()
        uploads.invalidate(BrowserUploads.pageChanged())
        dismissChatPreview()
        resolvePageModal()
        runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        liveRenderer?.clearCache(true)
        liveRenderer?.clearHistory()
        snapshots.clear()
        trail.clear()
        resetPageDiagnostics()
        navigateReader()
        windows.clear()
        activeWindowId = null
        activeUrl = ""
        activeTitle = ""
        textPage = null
        pendingSnapshotRestore = null
        elementRefs = emptyList()
        _state.update {
            it.copy(
                activeWindowId = null,
                windows = emptyList(),
                domains = emptyList(),
                url = "",
                title = "",
                readerText = "",
                chunkIndex = 0,
                chunkCount = 0,
                chunkAnchor = "",
                pageReady = false,
                visualScreenshot = null,
                downloadPrompt = null,
                notice = "Browser data cleared.",
            )
        }
        requestRendererTeardown()
    }

    /** Reader-first gets one interaction step, then the renderer is destroyed. */
    fun afterInteraction() {
        if (budget.tier == BrowserTier.ReaderFirst) requestRendererTeardown()
    }

    fun confirmDownload() {
        val prompt = _state.value.downloadPrompt ?: return
        enqueueDownload(prompt)
        _state.update { it.copy(downloadPrompt = null) }
    }

    fun dismissDownload() {
        _state.update { it.copy(downloadPrompt = null) }
    }

    fun selectWindow(id: String) {
        if (id == activeWindowId) return
        val target = windows[id] ?: snapshots.load(id) ?: return
        tabLoadJob?.cancel()
        tabLoadJob = null
        retireBrowserUse()
        cancelRecovery()
        paintWatchdog.reset()
        uploads.invalidate(BrowserUploads.pageChanged())
        historyView = null
        textPage = null
        windows[id] = target
        if (BrowserUrlPolicy.isBlankTab(target.currentUrl.orEmpty())) {
            showBlankTab(id)
            return
        }
        saveActiveSnapshot()
        activeWindowId = id
        snapshots.saveActiveWindow(id)
        activeUrl = target.currentUrl.orEmpty()
        activeTitle = target.title
        pendingSnapshotRestore = null
        unparkRenderer()
        refreshBudget()
        _state.update { it.copy(activeWindowId = id, url = activeUrl, title = activeTitle,
            fidelity = BrowserFidelity.Reloaded, windows = windowSummaries()) }
        val view = liveRenderer
        pendingSnapshotRestore = id to target
        if (view != null && activeUrl.isNotBlank()) {
            resetNativeHistoryOnFinish = true
            loadTab(view, activeUrl)
        } else if (activeUrl.isNotBlank()) {
            reopenVisibleTab(activeUrl)
        }
    }

    fun newWindow() = showBlankTab()

    private fun showBlankTab(id: String? = null) {
        tabLoadJob?.cancel()
        tabLoadJob = null
        retireBrowserUse()
        historyView = null
        if (renderer == null) saveActiveSnapshot() else requestRendererTeardown()
        activeWindowId = id ?: createWindow("about:blank", publish = false)
        snapshots.saveActiveWindow(activeWindowId)
        activeUrl = ""
        activeTitle = ""
        pendingSnapshotRestore = null
        cancelRecovery()
        pendingMainFrameError = null
        pageLoading = false
        textPage = null
        navigateReader()
        _state.update { it.copy(activeWindowId = activeWindowId, windows = windowSummaries(),
            url = "", title = "", readerMode = false, rendererVisible = false, pageReady = false,
            visualScreenshot = null, error = null, errorRetry = false, notice = null,
            loadValveNotice = null) }
    }

    fun closeWindow(id: String) {
        val wasActive = id == activeWindowId
        if (wasActive) {
            tabLoadJob?.cancel()
            tabLoadJob = null
        }
        val target = BrowserTabs.closeTarget(
            windowSummaries().map {
                BrowserWindowInfo(it.id, it.title, it.url, it.active)
            },
            activeWindowId,
            id,
        )
        if (wasActive) {
            retireBrowserUse()
            cancelRecovery()
            paintWatchdog.reset()
            uploads.invalidate(BrowserUploads.pageChanged())
            textPage = null
            readerSampleJob?.cancel()
            readerSampleJob = null
            unparkRenderer(verifyPaint = false)
        }
        windows.remove(id)
        snapshots.delete(id)
        if (wasActive) {
            activeWindowId = target.activeId
            snapshots.saveActiveWindow(activeWindowId)
            activeUrl = target.url
            activeTitle = target.title
            _state.update {
                it.copy(
                    activeWindowId = activeWindowId,
                    url = activeUrl,
                    title = activeTitle,
                    readerMode = target.readerMode,
                    readerText = target.readerText,
                    pageReady = target.pageReady,
                    windows = windowSummaries(),
                )
            }
            val next = activeWindowId?.let { windows[it] }
            pendingSnapshotRestore = activeWindowId?.let { nextId -> next?.let { nextId to it } }
            val view = liveRenderer
            if (view != null) {
                if (activeUrl.isNotBlank()) {
                    // Defer snapshot restoration to onPageFinished so closeWindow does not
                    // evaluate against the outgoing page or race the surviving tab's paint.
                    resetNativeHistoryOnFinish = true
                    loadTab(view, activeUrl)
                    view.requestLayout()
                    view.invalidate()
                } else {
                    pendingSnapshotRestore = null
                    resetNativeHistoryOnFinish = true
                    loadTab(view, "about:blank")
                }
            } else if (activeUrl.isNotBlank()) {
                reopenVisibleTab(activeUrl)
            }
        } else {
            _state.update { it.copy(windows = windowSummaries()) }
        }
    }

    private fun loadTab(view: WebView, url: String) {
        tabLoadJob?.cancel()
        tabLoadJob = scope.launch(Dispatchers.Main.immediate) {
            try {
                actionLock.withLock {
                    loadForInteraction(view, url, waitForExistingLoad = true, forceLoad = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BrowserFailure) {
                if (failure.code == "browser_timeout" || !_state.value.teardownRequested) {
                    showError(failure)
                }
            } catch (_: Exception) {
                if (!_state.value.teardownRequested) {
                    showError(BrowserFailure("browser_load_failed", "The page didn't load. Try again."))
                }
            }
        }
    }

    private fun reopenVisibleTab(url: String) {
        if (url.isBlank() || !_state.value.visible || liveRenderer != null) return
        scope.launch(Dispatchers.Main.immediate) {
            try {
                openVisual(url, userInitiated = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BrowserFailure) {
                showError(failure)
            } catch (_: Exception) {
                showError(BrowserFailure("browser_load_failed", "The page didn't load. Try again."))
            }
        }
    }

    suspend fun bookmark(): String {
        val writer = bookmarkWriter ?: throw BrowserFailure("browser_no_project", "Open a project to save a link.")
        val path = writer(activeTitle, activeUrl)
            ?: throw BrowserFailure("browser_no_project", "Open a project to save a link.")
        _state.update { it.copy(notice = "Saved link to $path.") }
        return path
    }

    private fun canTouchRenderer() =
        !_state.value.teardownRequested && rendererFailure == null && pendingRestart == null

    override fun onTrimMemory(level: Int) {
        refreshBudget()
        // UI_HIDDEN is numerically above RUNNING_LOW, but Home isn't a low-memory signal.
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            if (canTouchRenderer()) renderer?.clearCache(true)
            val active = activeWindowId
            windows.keys.filter { it != active }.forEach { windows.remove(it) }
            _state.update { it.copy(windows = windowSummaries()) }
            if (budget.tier == BrowserTier.ReaderFirst && canTouchRenderer()) requestRendererTeardown()
        }
    }

    override fun onLowMemory() { onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        val view = liveRenderer ?: return
        val navigation = readerCache.navigationToken
        val id = activeWindowId
        view.evaluateJavascript("window.scrollY") { raw ->
            if (view !== liveRenderer || activeWindowId != id ||
                navigation != readerCache.navigationToken) return@evaluateJavascript
            val value = raw.trim().trim('"').toIntOrNull() ?: 0
            if (value > 0) rotationScroll.capture(value)
        }
    }

    private fun createWindow(url: String, publish: Boolean = true): String {
        val id = UUID.randomUUID().toString()
        val capped = BrowserSnapshotCodec.capWindows(windows.values.toList(), activeWindowId)
        if (capped.size >= BrowserSnapshotCodec.MAX_WINDOWS) {
            capped.filter { it.id != activeWindowId }.minByOrNull { it.lastUsedAt }?.let {
                windows.remove(it.id); snapshots.delete(it.id)
            }
        }
        windows[id] = BrowserSnapshot(id, historyUrls = listOf(url), historyIndex = 0)
        activeWindowId = id
        snapshots.save(windows.getValue(id))
        snapshots.saveActiveWindow(id)
        if (publish) _state.update { it.copy(activeWindowId = id, windows = windowSummaries()) }
        return id
    }

    private fun updateActiveWindow(url: String, title: String, publish: Boolean = true) {
        val id = activeWindowId ?: createWindow(url, publish)
        val current = windows[id] ?: BrowserSnapshot(id)
        val updated = current.copy(title = title, historyUrls = listOf(url), historyIndex = 0,
            scrollY = if (current.currentUrl == url) current.scrollY else 0,
            formFields = if (current.currentUrl == url) current.formFields else emptyMap(),
            lastUsedAt = System.currentTimeMillis(), fidelity = BrowserFidelity.Full)
        windows[id] = updated
        snapshots.save(updated)
        if (publish) _state.update { it.copy(windows = windowSummaries()) }
    }

    private fun saveActiveSnapshot() {
        val targetStore = snapshots
        val id = activeWindowId ?: return
        val current = windows[id] ?: return
        val url = activeUrl.ifBlank { current.currentUrl.orEmpty() }
        val saved = current.copy(title = activeTitle, historyUrls = listOf(url), historyIndex = 0,
            scrollY = if (current.currentUrl == url) viewportY ?: current.scrollY else 0,
            formFields = if (current.currentUrl == url) current.formFields else emptyMap(),
            lastUsedAt = System.currentTimeMillis())
        windows[id] = saved
        targetStore.save(saved)
        targetStore.saveActiveWindow(id)
        if (pendingRestart != null) return
        val view = renderer?.takeIf { it !== goneRenderer && rendererFailure == null && _state.value.pageReady } ?: return
        val navigation = readerCache.navigationToken
        view.evaluateJavascript(snapshotScript()) { raw ->
            if (snapshots !== targetStore || view !== renderer || view === goneRenderer ||
                activeWindowId != id || navigation != readerCache.navigationToken) return@evaluateJavascript
            val latest = windows[id]?.takeIf { it.currentUrl == saved.currentUrl } ?: return@evaluateJavascript
            if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return@evaluateJavascript
            val updated = latest.copy(scrollY = viewportY ?: parseScrollY(raw), formFields = parseSafeFields(raw))
            windows[id] = updated
            targetStore.save(updated)
        }
        captureThumbnail(view, id)
    }

    private fun captureThumbnail(view: WebView, id: String) {
        val targetStore = snapshots
        scope.launch {
            if (snapshots !== targetStore || view !== renderer || view === goneRenderer || rendererFailure != null) return@launch
            val (width, height) = browserBitmapSize(view.width, view.height, 320)
            val thumb = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                drawScaled(view, thumb)
                val file = targetStore.thumbnail(id)
                FileOutputStream(file).use { bitmap -> thumb.compress(Bitmap.CompressFormat.WEBP, 70, bitmap) }
                val snapshot = windows[id] ?: return@launch
                windows[id] = snapshot.copy(thumbnailFile = file.absolutePath)
                snapshots.save(snapshot.copy(thumbnailFile = file.absolutePath))
                _state.update { it.copy(windows = windowSummaries()) }
            } catch (failure: RuntimeException) {
                android.util.Log.w("BrowserHost", "Thumbnail unavailable", failure)
            } catch (failure: java.io.IOException) {
                android.util.Log.w("BrowserHost", "Thumbnail could not be saved", failure)
            } finally { thumb.recycle() }
        }
    }

    private fun snapshotScript(): String =
        "(function(){var f=[];[].forEach.call(document.querySelectorAll('input,textarea,select')," +
            "function(e){if(!e.name||e.type==='password'||e.type==='hidden')return;" +
            "f.push({name:e.name,type:e.type||'text',autocomplete:e.getAttribute('autocomplete')||''," +
            "value:String(e.value||'').slice(0,2000)});});" +
            "return JSON.stringify({scrollY:window.scrollY,fields:f});})()"

    private fun parseScrollY(raw: String): Int =
        BrowserJsParsers.parseSnapshotScrollY(raw)

    private fun parseSafeFields(raw: String): Map<String, String> {
        val clean = BrowserElementRefs.unwrapJsResult(raw)
        if (clean.isEmpty()) return emptyMap()
        val json = runCatching { org.json.JSONObject(clean) }.getOrNull() ?: return emptyMap()
        val array = json.optJSONArray("fields") ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val field = BrowserFormField(item.optString("name"), item.optString("type", "text"),
                item.optString("autocomplete"), "")
            if (!BrowserFormSafety.isSensitive(field)) result[field.name] = item.optString("value")
        }
        return result
    }

    private fun windowSummaries(): List<BrowserWindowSummary> {
        tabIcons.keys.retainAll(windows.keys)
        return windows.values.map {
            val url = it.currentUrl.orEmpty()
            val icon = tabIcons[it.id]?.takeIf { (loaded, _) -> loaded == url }?.second
            BrowserWindowSummary(it.id, it.title.ifBlank { it.currentUrl ?: "Untitled" },
                url, it.fidelity, it.id == activeWindowId, it.thumbnailFile, icon)
        }
    }

    private fun recordVisit(url: String, preview: Boolean = false, publish: Boolean = true) {
        if (url.isBlank() || url == "about:blank") return
        trail.record(url, preview)
        if (publish) _state.update { it.copy(domains = trail.visits) }
    }

    @Suppress("DEPRECATION")
    private fun configure(view: WebView) {
        val s = view.settings
        val desktop = _state.value.desktopMode
        s.javaScriptEnabled = _state.value.allowJs
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.useWideViewPort = desktop
        s.loadWithOverviewMode = desktop
        s.userAgentString = BrowserFingerprint.visualUserAgent(app, desktop)
        s.setSupportZoom(true)
        s.setBuiltInZoomControls(false)
        s.setDisplayZoomControls(false)
        s.mediaPlaybackRequiresUserGesture = true
        s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.allowFileAccessFromFileURLs = false
        s.allowUniversalAccessFromFileURLs = false
        s.textZoom = (app.resources.configuration.fontScale * 100).toInt().coerceIn(50, 200)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            s.safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, !_state.value.blockThirdParty)
    }

    private fun BrowserUiState.chatPageAfterVisit(address: String): BrowserChatPage? = chatPage?.let { page ->
        when {
            page.url != url || address == "about:blank" -> page
            page.url == address -> BrowserChatPage(address, activeTitle.ifBlank { page.title }, page.excerpt)
            else -> BrowserChatPage(address, activeTitle)
        }
    }

    private fun clientFor(view: WebView): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (view !== liveRenderer) return true
            val target = request.url.toString()
            val restoring = pendingRestart?.takeIf { it.restoring }
            if (request.isForMainFrame && restoring != null &&
                (target != restoring.page.url || !request.method.equals("GET", ignoreCase = true))) {
                unsafeNavigation = true
                pageFinished?.completeExceptionally(changedDuringRecovery())
                return true
            }
            if (request.isForMainFrame && request.isRedirect && request.method.equals("GET", true) &&
                requestedGet?.view === view) startedLocation = target
            if (request.isForMainFrame) uploads.invalidate(BrowserUploads.pageChanged())
            if (request.isForMainFrame && request.hasGesture() && !request.isRedirect) historyView = null
            if (target.startsWith("http://") || target.startsWith("https://")) return false
            return true
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (view !== liveRenderer) return
            uploads.invalidate(BrowserUploads.pageChanged())
            val state = _state.value
            if (view !== renderer || state.teardownRequested || url.isNullOrBlank()) return
            val traversing = view === historyView
            if (!traversing && (isReload || pageLoading || resetNativeHistoryOnFinish || !state.pageReady || textPage != null ||
                    view.url != url || activeUrl == url)) return
            navigateReader()
            activeUrl = url
            updateActiveWindow(url, activeTitle, publish = false)
            _state.update { it.copy(url = url, chatPage = it.chatPageAfterVisit(url), windows = windowSummaries()) }
            if (traversing && !pageLoading) {
                pageFinished?.complete(Unit)
                pageFinished = null
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            if (view !== liveRenderer || rejectsRecoveryLocation(url, starting = true)) return
            val direct = requestedGet?.takeIf { it.view === view }
            if (direct != null && startedLocation == null &&
                direct.url.substringBefore('#') != url?.substringBefore('#')) return
            startedLocation = url
            commitProbe?.cancel()
            pendingMainFrameError = null
            _state.update { it.copy(pageReady = false) }
            uploads.invalidate(BrowserUploads.pageChanged())
            resetPageDiagnostics()
            navigateReader()
            recordRenderProcess(view)
            resolvePageModal()
            pageLoading = true
            viewportY = null
            installPageHook(view)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (!matchesDocument(view, url) || !_state.value.allowJs || !pageLoading) return
            val navigation = readerCache.navigationToken
            commitProbe?.cancel()
            commitProbe = scope.launch {
                // A usable DOM can arrive while subresources keep onPageFinished pending.
                repeat(4) {
                    if (navigation != readerCache.navigationToken || !matchesDocument(view, url) || !pageLoading) return@launch
                    val ready = try {
                        evaluate(view, "document.readyState", dispatch = false)
                    } catch (_: BrowserFailure) { return@launch }
                    if (navigation != readerCache.navigationToken || !matchesDocument(view, url) || !pageLoading) return@launch
                    if (ready in setOf("\"interactive\"", "\"complete\"")) {
                        publishDocument(view, url)
                        return@launch
                    }
                    delay(300)
                }
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (view !== liveRenderer) return
            publishDocument(view, url ?: view.url ?: return)
        }

        private fun publishDocument(view: WebView, location: String) {
            if (view !== liveRenderer) return
            val actual = view.url ?: return
            if (rejectsRecoveryLocation(actual) || rejectsRecoveryLocation(location, starting = true)) return
            if (!matchesDocument(view, location) || pendingMainFrameError != null) return
            if (!pageLoading && _state.value.pageReady && actual == activeUrl) return
            if (pendingRestart?.restoring == true && !anonymousRecovery(actual)) {
                unsafeNavigation = true
                pageFinished?.completeExceptionally(changedDuringRecovery())
                return
            }
            requestedGet = null
            startedLocation = null
            if (!unsafeNavigation &&
                mainGet?.let { it.view === view && it.url == actual && it.humanInput == humanInput.get() } == true) {
                humanEditedPage = false
            }
            if (resetNativeHistoryOnFinish) {
                resetNativeHistoryOnFinish = false
                view.clearHistory()
            }
            recordRenderProcess(view)
            pageLoading = false
            if (!BrowserAuthGuard.isLoopback(actual)) {
                runCatching { view.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT }
            }
            if (historyView === view) historyView = null
            installPageHook(view)
            installNetworkHook(view)
            activeUrl = actual
            navigateReader()
            if (actual == "about:blank" && activeWindowId == null) {
                activeTitle = ""
                pageFinished?.complete(Unit)
                pageFinished = null
                _state.update { it.copy(url = "", title = "", pageReady = false) }
                return
            }
            activeTitle = view.title.orEmpty()
            recordVisit(actual)
            updateActiveWindow(actual, activeTitle, publish = false)
            activeWindowId?.let { id ->
                val favicon = view.favicon
                if (favicon != null && !favicon.isRecycled && actual != "about:blank") {
                    tabIcons[id] = actual to android.graphics.Bitmap.createScaledBitmap(favicon, 32, 32, true)
                } else tabIcons.remove(id)
            }
            val ready = pageFinished
            pageFinished = null
            _state.update { it.copy(url = actual, title = activeTitle,
                chatPage = it.chatPageAfterVisit(actual),
                mode = BrowserMode.Renderer, rendererVisible = true, pageReady = true,
                fidelity = BrowserFidelity.Reloaded, windows = windowSummaries(), activeWindowId = activeWindowId) }
            refreshBudget()
            schedulePostLoadBudgetChecks()
            val pending = pendingSnapshotRestore?.takeIf { (windowId, _) -> windowId == activeWindowId }?.second
            pendingSnapshotRestore = null
            val recovery = pendingRestart?.takeIf { it.restoring }
            if (recovery != null) {
                if (recovery.page == recoveryPage() && view.url == actual) restoreScroll(view, recovery.scrollY)
            } else if (pending != null && pending.currentUrl == actual) {
                loadSnapshotState(view, pending)
            } else {
                val windowScroll = activeWindowId?.let { windows[it]?.scrollY } ?: 0
                if (windowScroll > 0 || rotationScroll.target > 0) {
                    restoreScroll(view, maxOf(windowScroll, rotationScroll.target))
                }
            }
            if (view !== historyView) armPaintWatchdog(actual)
            ready?.complete(Unit)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            // Observe the method but never intercept a main-frame document.
            if (request.isForMainFrame) {
                if (view === renderer) {
                    val safeHeaders = request.requestHeaders.keys.none {
                        it.equals("Authorization", true) || it.equals("Cookie", true) || it.equals("Proxy-Authorization", true)
                    }
                    val get = request.method.equals("GET", ignoreCase = true) && safeHeaders
                    if (!get) unsafeNavigation = true
                    val requested = requestedGet
                    mainGet = when {
                        !get -> null
                        requested != null -> requested.takeIf {
                            it.view === view &&
                                it.url.substringBefore('#') == request.url.toString().substringBefore('#') &&
                                it.humanInput == humanInput.get()
                        }
                        // History traversal has no beginGet; a safe main-frame GET is its proof.
                        view === historyView -> ObservedMainGet(view, request.url.toString(), humanInput.get())
                        else -> null
                    }
                }
                return null
            }
            val rules = BrowserDiet.rulesFor(budget.tier, _state.value.fullPage)
            val url = request.url.toString()
            val tracker = BrowserDiet.isTrackerHost(request.url.host.orEmpty())
            val kind = BrowserDiet.classifyResource(
                url = url,
                isForMainFrame = request.isForMainFrame,
                acceptHeader = request.requestHeaders["Accept"],
                secFetchDest = request.requestHeaders.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", true) }?.value,
            )
            val declared = request.requestHeaders["Content-Length"]?.toLongOrNull() ?: 0L
            if (BrowserDiet.shouldBlock(url, kind, declared, rules, isForMainFrame = request.isForMainFrame)) {
                if (kind == BrowserResourceKind.Image && !tracker) {
                    return WebResourceResponse("image/png", "binary",
                        ByteArrayInputStream(BrowserDiet.placeholderPng()))
                }
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: android.webkit.WebResourceError,
        ) {
            if (view !== renderer || _state.value.teardownRequested) return
            recordRenderProcess(view)
            val description = error.description?.toString().orEmpty()
            if (request.isForMainFrame && matchesFailure(view, request.url.toString())) {
                pageLoading = false
                pendingMainFrameError = if (description.contains("CLEARTEXT", ignoreCase = true)) {
                    BrowserFailure("browser_cleartext_blocked",
                        "Cleartext http:// was blocked for ${request.url}. Use https://, or pass preview_root/preview_entry for local files.")
                } else if (error.errorCode == ERROR_CONNECT && BrowserAuthGuard.isLoopback(request.url.toString())) {
                    BrowserFailure("browser_loopback_unreachable", "The local server refused the connection. Start the project preview or server and try again.")
                } else {
                    BrowserFailure("browser_load_failed",
                        "Failed to load ${request.url}: $description. Check the URL, network, or server process.")
                }
            }
            if (request.isForMainFrame && matchesFailure(view, request.url.toString())) {
                pendingMainFrameError?.let { pageFinished?.completeExceptionally(it) }
            }
            if (!BrowserConsoleRules.isFaviconUrl(request.url.toString())) {
                consoleBuffer.add(BrowserConsoleLevel.NetworkError, "webview", 0,
                    "$description ${request.url}", request.url.toString())
            }
            super.onReceivedError(view, request, error)
        }

        override fun onReceivedHttpAuthRequest(view: WebView, handler: android.webkit.HttpAuthHandler,
                                               host: String, realm: String) {
            if (view !== liveRenderer) { handler.cancel(); return }
            unsafeNavigation = true
            super.onReceivedHttpAuthRequest(view, handler, host, realm)
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (view !== renderer || _state.value.teardownRequested) return
            recordRenderProcess(view)
            if (request.isForMainFrame && matchesFailure(view, request.url.toString())) {
                lastMainHttpStatus = errorResponse.statusCode
                if (lastMainHttpStatus in setOf(401, 403, 407)) unsafeNavigation = true
            }
            if (errorResponse.statusCode >= 400 &&
                !BrowserConsoleRules.isFaviconUrl(request.url.toString())) {
                consoleBuffer.add(BrowserConsoleLevel.NetworkError, "http", 0,
                    "HTTP ${errorResponse.statusCode} ${request.url}", request.url.toString())
            }
            super.onReceivedHttpError(view, request, errorResponse)
        }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
            processRegistry.onProcessGoneForView(view)
            val cause = when (detail?.didCrash()) {
                true -> "crash"
                false -> "kill"
                null -> "unknown"
            }
            val disposition = when (view) {
                pendingGoneView, releasingView -> "release"
                renderer -> if (_state.value.teardownRequested) "closing" else "live"
                else -> "stale"
            }
            logRendererExit(detail, cause, disposition)
            if (view === pendingGoneView) {
                android.util.Log.d("BrowserHost", "gone-handler cleanup started")
                pendingGoneJob?.cancel()
                pendingGoneJob = null
                pendingGoneView = null
                destroyGoneView(view)
                return true
            }
            if (view === releasingView) return true
            if (view !== renderer) {
                android.util.Log.d("BrowserHost", "onRenderProcessGone for a stale view ignored")
                return true
            }
            goneRenderer = view
            if (!_state.value.teardownRequested) {
                val recovering = prepareRestart(cause)
                val reason = when (detail?.didCrash()) {
                    true -> "The page renderer crashed."
                    false -> "Android killed the page renderer. Memory pressure is possible. Close an unused app."
                    null -> "The page renderer stopped; Android did not give a cause."
                }
                val failure = BrowserFailure("browser_renderer_died",
                    "$reason Reopen and inspect the page before repeating an action. A submission may have gone through.")
                unreportedDeath.set(failure)
                failRenderer(failure, recovering)
            }
            return true
        }
    }

    private fun observed(failure: BrowserFailure): BrowserFailure {
        unreportedDeath.compareAndSet(failure, null)
        return failure
    }

    internal fun rendererStartFailed(cause: Throwable) {
        if (rendererStartFailure != null) return
        // WebView providers sometimes wrap the allocation failure in a RuntimeException.
        val oom = generateSequence(cause) { it.cause }.take(8).any { it is OutOfMemoryError }
        val failure = if (oom) BrowserFailure("browser_renderer_oom",
            "Rivet ran out of memory starting the page view. Close an unused app and reopen the page. Reader mode can fetch public text.")
        else BrowserFailure("browser_renderer_unavailable",
            "The page renderer could not start. Check the system WebView provider, then reopen the page or use reader mode.")
        val ready = rendererReady
        if (ready != null && !ready.isCompleted) {
            rendererStartFailure = failure
            headlessAttachJob?.cancel()
            headlessAttachJob = null
            ready.completeExceptionally(failure)
        } else {
            failRenderer(failure)
        }
    }

    private fun failRenderer(failure: BrowserFailure, recovering: Boolean = false) {
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        rendererFailure = failure
        val message = if (recovering) null else browserNoticeCopy(failure.code, failure.message).text
        _state.update {
            it.copy(pageReady = false, error = message, errorRetry = !recovering,
                chatBrowserWorking = recovering && it.chatBrowserWorking,
                chatBrowserError = if (it.chatPage != null) message else null,
                chatBrowserRetryUrl = if (!recovering && failure.code == "browser_renderer_unavailable")
                    it.chatPage?.url else null)
        }
        rendererEnded.complete(failure)
        rendererReady?.completeExceptionally(failure)
        requestRendererTeardown()
    }

    private suspend fun ensureRenderer(showWatch: Boolean = true,
                                       agentAction: Boolean = true,
                                       recovery: RendererRestart? = null): WebView = withContext(Dispatchers.Main.immediate) {
        if (recovery == null) unreportedDeath.getAndSet(null)?.let { throw it }
        textPage?.let {
            activeUrl = it.document.url
            activeTitle = it.document.title
        }
        refreshBudget()
        if (!BrowserGovernor.canOpenRenderer(budget.tier, interaction = true)) {
            throw BrowserFailure("browser_renderer_blocked", BrowserGovernor.refusalReason(budget))
        }
        idleJob?.cancel()
        idleJob = null
        idleArming.onActivity()
        lastActivityAt = System.currentTimeMillis()
        if (_state.value.teardownRequested || goneRenderer != null) {
            withTimeoutOrNull(2_500) {
                while (_state.value.teardownRequested || goneRenderer != null) delay(50)
            } ?: throw BrowserFailure("browser_teardown_pending",
                "The visual browser is resetting. Try again in a moment.")
        }
        requireCurrentAction()
        if (recovery != null) requireRestart(recovery)
        if (!backend.current.value.builtIn) throw BrowserFailure("browser_backend_changed")
        textPage = null
        if (agentAction) markChatBrowserWork()
        val existing = renderer
        if (existing != null) {
            rendererReady = null
            _state.update { it.copy(rendererVisible = true, chatBrowserError = null, error = null,
                watchVisible = it.watchVisible || showWatch || (agentAction && it.agentRunActive),
                agentRendererUse = it.agentRendererUse || agentAction) }
            return@withContext existing
        }
        var retried = false
        while (true) {
            rendererFailure = null
            rendererStartFailure = null
            val ready = CompletableDeferred<WebView>()
            rendererReady = ready
            _state.update { it.copy(rendererVisible = true, chatBrowserError = null, error = null,
                rendererGeneration = it.rendererGeneration + 1,
                watchVisible = it.watchVisible || showWatch || (agentAction && it.agentRunActive),
                agentRendererUse = it.agentRendererUse || agentAction) }
            scheduleHeadlessAttach(ready)
            try {
                val attached = withTimeoutOrNull(8_000) { ready.await() }
                    ?: throw BrowserFailure("browser_renderer_unavailable",
                        "The page renderer did not start in 8s. Try again or open the page in reader mode.")
                awaitLaidOut(attached)
                return@withContext attached
            } catch (failure: BrowserFailure) {
                val startFailure = rendererStartFailure
                rendererStartFailure = null
                // An action may already have reached the page; a second start could double-execute it.
                if (startFailure != null && !retried && !actionMayHaveActed()) {
                    retried = true
                    releaseFailedStartRenderer()
                    continue
                }
                if (startFailure != null) failRenderer(startFailure)
                else if (failure.code == "browser_renderer_unavailable" && rendererFailure !== failure) failRenderer(failure)
                throw observed(failure)
            } catch (cancelled: CancellationException) {
                rendererStartFailure?.let {
                    rendererStartFailure = null
                    failRenderer(it)
                }
                if (rendererReady === ready && !_state.value.teardownRequested) requestRendererTeardown()
                throw cancelled
            } finally {
                if (rendererReady === ready) rendererReady = null
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("renderer start loop cannot finish")
    }

    private suspend fun releaseFailedStartRenderer() {
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        if (renderer == null) return
        requestRendererTeardown()
        val released = withTimeoutOrNull(2_500) {
            while (renderer != null || _state.value.teardownRequested) delay(50)
            true
        } == true
        if (!released) {
            renderer?.let { releaseRenderer(it) }
            finishRendererTeardown(null)
        }
    }

    private fun scheduleHeadlessAttach(ready: CompletableDeferred<WebView>) {
        headlessAttachJob?.cancel()
        headlessAttachJob = scope.launch(Dispatchers.Main.immediate) {
            kotlinx.coroutines.delay(HEADLESS_ATTACH_GRACE_MS)
            if (renderer == null && rendererReady === ready && !_state.value.teardownRequested &&
                rendererFailure == null) {
                attachHeadless(ready)
            }
        }
    }

    private fun attachHeadless(ready: CompletableDeferred<WebView>) {
        if (renderer != null || rendererReady !== ready || _state.value.teardownRequested ||
            rendererFailure != null) return
        val view = try {
            headlessRendererFactory(headlessWebViewContext(app))
        } catch (failure: RuntimeException) {
            android.util.Log.w("BrowserHost", "Headless WebView startup failed", failure)
            rendererStartFailed(failure)
            return
        } catch (failure: OutOfMemoryError) {
            android.util.Log.w("BrowserHost", "Headless WebView startup ran out of memory", failure)
            rendererStartFailed(failure)
            return
        }
        val metrics = app.resources.displayMetrics
        val width = metrics.widthPixels.takeIf { it > 1 } ?: 800
        val height = metrics.heightPixels.takeIf { it > 1 } ?: 1200
        try {
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            headlessRenderer = view
            headlessAttachJob = null
            attach(view)
        } catch (failure: RuntimeException) {
            android.util.Log.w("BrowserHost", "Headless WebView attach failed", failure)
            headlessAttachFailed(view, failure)
        } catch (failure: OutOfMemoryError) {
            android.util.Log.w("BrowserHost", "Headless WebView attach ran out of memory", failure)
            headlessAttachFailed(view, failure)
        }
    }

    private fun headlessAttachFailed(view: WebView, failure: Throwable) {
        if (renderer !== view) {
            if (headlessRenderer === view) headlessRenderer = null
            destroyDetachedView(view)
        }
        rendererStartFailed(failure)
    }

    /** The UI host takes over an already-loaded headless view instead of replacing it. */
    internal fun adoptHeadlessRenderer(): WebView? {
        val view = headlessRenderer ?: return null
        if (view !== renderer || _state.value.teardownRequested || rendererFailure != null) return null
        headlessRenderer = null
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        return view
    }

    private fun requireRenderer(view: WebView) {
        if (view !== renderer || _state.value.teardownRequested || rendererFailure != null) {
            throw rendererFailure?.let(::observed) ?: BrowserFailure("browser_renderer_lost", "The page view was released. Try again.")
        }
    }

    private suspend fun <T> awaitReply(view: WebView, reply: CompletableDeferred<T>): T {
        requireRenderer(view)
        return select {
            rendererEnded.onAwait { throw observed(it) }
            reply.onAwait { it }
        }.also { requireRenderer(view) }
    }

    private fun matchesDocument(view: WebView, url: String): Boolean =
        view === liveRenderer && view.url?.substringBefore('#') == url.substringBefore('#') && matchesFailure(view, url)

    private fun matchesFailure(view: WebView, url: String): Boolean {
        if (view !== liveRenderer) return false
        val requested = startedLocation ?: requestedGet?.takeIf { it.view === view }?.url
        return requested == null || requested.substringBefore('#') == url.substringBefore('#')
    }

    private fun beginGet(view: WebView, url: String, hardReload: Boolean = false) {
        commitProbe?.cancel()
        startedLocation = null
        pendingMainFrameError = null
        requestedGet = ObservedMainGet(view, url, humanInput.get())
        mainGet = null
        unsafeNavigation = false
        pageLoading = true
        if (hardReload) runCatching { view.clearCache(true) }
        val bypass = hardReload || BrowserAuthGuard.isLoopback(url)
        runCatching {
            view.settings.cacheMode = if (bypass) android.webkit.WebSettings.LOAD_NO_CACHE
            else android.webkit.WebSettings.LOAD_DEFAULT
        }
        navigateReader()
        _state.update { it.copy(pageReady = false) }
        view.loadUrl(url)
    }

    private suspend fun awaitDocument(view: WebView) {
        requireRenderer(view)
        pendingMainFrameError?.let { throw it }
        if (pageLoading) {
            loadForInteraction(view, activeUrl, waitForExistingLoad = true, onlyWait = true)
        }
        requireRenderer(view)
        pendingMainFrameError?.let { throw it }
        if (!_state.value.pageReady || view.url != activeUrl || BrowserUrlPolicy.isBlankTab(activeUrl)) {
            throw BrowserFailure("browser_page_loading", "The page is not ready yet. Check the address and open it again if needed.")
        }
    }

    private suspend fun loadForInteraction(
        view: WebView,
        url: String,
        waitForExistingLoad: Boolean = false,
        recovery: RendererRestart? = null,
        onlyWait: Boolean = false,
        forceLoad: Boolean = false,
        hardReload: Boolean = false,
    ) = withContext(Dispatchers.Main.immediate) {
        requireRenderer(view)
        if (_state.value.readerMode) unparkRenderer()
        if (url.isBlank()) throw BrowserFailure("browser_not_open", "Open a page first.")
        val alreadyHere = onlyWait || (!forceLoad && view.url == url &&
            (_state.value.pageReady || pageLoading))
        if (alreadyHere && (!waitForExistingLoad || !pageLoading)) return@withContext
        val ready = CompletableDeferred<Unit>()
        pageFinished = ready
        try {
            if (!alreadyHere) {
                requireCurrentAction()
                requireRenderer(view)
                if (recovery != null) requireRestart(recovery)
                markActionDispatched()
                beginGet(view, url, hardReload)
            }
            withTimeoutOrNull(30_000) { awaitReply(view, ready) }
                ?: throw BrowserFailure("browser_timeout",
                    "The page did not finish loading in 30s. Try reader mode or check the server.")
        } finally {
            finishNavigationWait(view, ready)
        }
    }

    private fun finishNavigationWait(view: WebView, ready: CompletableDeferred<Unit>) {
        if (pageFinished !== ready) return
        pageFinished = null
        if (!ready.isCompleted && view === renderer && rendererFailure == null && !_state.value.teardownRequested) {
            view.stopLoading()
            requestRendererTeardown()
        }
    }

    private suspend fun evaluate(view: WebView, script: String, dispatch: Boolean = true,
                                 mutatesPage: Boolean = false): String =
        withContext(Dispatchers.Main.immediate) {
            requireCurrentAction()
            requireRenderer(view)
            val reply = CompletableDeferred<String>()
            if (mutatesPage) markPageAction()
            if (dispatch) markActionDispatched()
            view.evaluateJavascript(script) { reply.complete(it.orEmpty()) }
            awaitScript(view, reply)
        }

    private suspend fun awaitScript(view: WebView, reply: CompletableDeferred<String>): String =
        withTimeoutOrNull(5_000) { awaitReply(view, reply) } ?: throw BrowserFailure("browser_eval_timeout",
            "The page did not answer in 5s. Check browser_status before retrying.")

    private fun jsonString(value: String?): String =
        if (value == null) "null" else org.json.JSONObject.quote(value)

    /** A small, read-only frame of the same WebView owned by BrowserHost. */
    internal fun chatPreviewFrame(): Bitmap? {
        val state = _state.value
        if (state.chatPage?.url != state.url || state.teardownRequested || !state.pageReady ||
            state.error != null || !BrowserGovernor.canTakeScreenshot(state.tier)) return null
        val view = liveRenderer ?: return null
        if (view.width == 0 || view.height == 0) return null
        val scale = minOf(640f / view.width, 1f)
        val height = minOf(view.height.toFloat(), view.width * 9f / 16f)
        val bitmap = Bitmap.createBitmap((view.width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            view.draw(canvas)
            bitmap
        } catch (_: RuntimeException) {
            bitmap.recycle()
            null
        }
    }

    private suspend fun captureScreenshot(view: WebView, maxEdge: Int? = null,
                                          check: suspend () -> Unit = {},
                                          canvasCapture: BrowserCanvasCapture? = null,
                                          probe: BrowserPageProbe? = null,
                                          framesRequested: Int = 0,
                                          framesRendered: Int = 0,
                                          frozen: Boolean = false,
                                          savePng: Boolean = false): BrowserShot = withContext(Dispatchers.Main) {
        requireCurrentAction()
        requireRenderer(view)
        val viewWidth = view.width
        val viewHeight = view.height
        val (width, height) = browserBitmapSize(viewWidth, viewHeight, maxEdge)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var pendingCopy: CompletableDeferred<Boolean>? = null
        try {
            markActionDispatched()
            val location = IntArray(2).also { view.getLocationInWindow(it) }
            val activity = findActivity(view.context)
            val ok = if (_state.value.visible && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
                val done = CompletableDeferred<Boolean>()
                PixelCopy.request(activity.window,
                    android.graphics.Rect(location[0], location[1],
                        location[0] + view.width, location[1] + view.height), bitmap,
                    { result -> done.complete(result == PixelCopy.SUCCESS) },
                    Handler(Looper.getMainLooper()))
                pendingCopy = done
                withTimeoutOrNull(5_000) { awaitReply(view, done) } ?: throw BrowserFailure(
                    "browser_timeout", "The browser screenshot did not finish in 5s. Check the page and try again.")
            } else false
            requireCurrentAction()
            requireRenderer(view)
            check()
            if (!ok) drawScaled(view, bitmap)
            val composite = canvasCapture?.let {
                BrowserCanvasComposer.composite(bitmap, it, probe?.cssWidth ?: 0, probe?.cssHeight ?: 0)
            }
            val extension = if (savePng) "png" else "webp"
            val file = shotStore.newShot(System.currentTimeMillis(), extension)
            FileOutputStream(file).use {
                if (savePng) bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                else bitmap.compress(Bitmap.CompressFormat.WEBP, 80, it)
            }
            val dpr = probe?.devicePixelRatio?.takeIf { it > 0.0 }
                ?: runCatching { view.resources.displayMetrics.density.toDouble() }.getOrNull()?.takeIf {
                    it > 0.0 && viewWidth > 0
                } ?: 0.0
            val cssWidth = probe?.cssWidth?.takeIf { it > 0 }
                ?: if (dpr > 0.0) (viewWidth / dpr).toInt() else 0
            val cssHeight = probe?.cssHeight?.takeIf { it > 0 }
                ?: if (dpr > 0.0) (viewHeight / dpr).toInt() else 0
            BrowserShot(file.absolutePath, width, height,
                mime = if (savePng) "image/png" else "image/webp",
                canvasCount = canvasCapture?.layers?.size ?: 0,
                canvasesCaptured = composite?.captured ?: 0,
                canvasWarning = composite?.warning,
                framesRequested = framesRequested,
                framesRendered = framesRendered,
                frozen = frozen,
                devicePixelRatio = dpr,
                cssViewportWidth = cssWidth,
                cssViewportHeight = cssHeight,
                viewportWidth = viewWidth,
                viewportHeight = viewHeight)
        } finally {
            val copy = pendingCopy
            if (copy == null || copy.isCompleted) bitmap.recycle()
            else copy.invokeOnCompletion { bitmap.recycle() }
        }
    }

    private fun drawScaled(view: WebView, bitmap: Bitmap) {
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width.toFloat() / view.width.coerceAtLeast(1),
            bitmap.height.toFloat() / view.height.coerceAtLeast(1))
        view.draw(canvas)
    }

    private fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is android.content.ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun restoreScroll(view: WebView, target: Int) {
        if (target <= 0) return
        if (rotationScroll.target != target) rotationScroll.capture(target)
        applyScrollRestore(view)
    }

    private fun applyScrollRestore(view: WebView) {
        if (view !== renderer || view === goneRenderer || _state.value.teardownRequested) return
        val offset = rotationScroll.attempt(view.contentHeight)
        if (offset != null) {
            view.scrollTo(0, offset)
            rotationScroll.clear()
            scrollLayoutListener?.let {
                view.removeOnLayoutChangeListener(it)
                scrollLayoutListener = null
            }
            return
        }
        if (scrollLayoutListener == null) {
            val nav = readerCache.navigationToken
            val epoch = recoveryEpoch.get()
            lateinit var listener: android.view.View.OnLayoutChangeListener
            listener = android.view.View.OnLayoutChangeListener {
                    changed, _, _, _, _, _, _, _, _ ->
                if (scrollLayoutListener !== listener || view !== liveRenderer) return@OnLayoutChangeListener
                if (nav != readerCache.navigationToken || epoch != recoveryEpoch.get()) {
                    changed.removeOnLayoutChangeListener(listener)
                    scrollLayoutListener = null
                    rotationScroll.clear()
                } else if (view.contentHeight >= rotationScroll.target) {
                    val landed = rotationScroll.attempt(view.contentHeight)
                    if (landed != null) {
                        changed.scrollTo(0, landed)
                        rotationScroll.clear()
                    }
                    changed.removeOnLayoutChangeListener(listener)
                    if (scrollLayoutListener === listener) scrollLayoutListener = null
                }
            }
            scrollLayoutListener = listener
            view.addOnLayoutChangeListener(listener)
            view.post {
                if (scrollLayoutListener === listener && nav == readerCache.navigationToken &&
                    epoch == recoveryEpoch.get()) applyScrollRestore(view)
            }
        }
    }

    private fun loadSnapshotState(view: WebView, snapshot: BrowserSnapshot) {
        view.post {
            if (view !== renderer || view === goneRenderer || _state.value.teardownRequested ||
                snapshot.id != activeWindowId || snapshot.currentUrl != activeUrl || view.url != activeUrl) return@post
            restoreScroll(view, snapshot.scrollY)
            // Form restoration is deliberately name/value only; sensitive fields were
            // filtered out when the snapshot was made.
            val fields = snapshot.formFields
            if (fields.isNotEmpty()) {
                val script = "(function(){var f=${org.json.JSONObject(fields)};" +
                    "var els=document.querySelectorAll('input,textarea,select');" +
                    "for(var k in f){if(!Object.prototype.hasOwnProperty.call(f,k))continue;" +
                    "for(var i=0;i<els.length;i++){var e=els[i];" +
                    "if(e.name===k){var t=(e.type||'').toLowerCase();" +
                    "if(t!=='password'&&t!=='hidden'&&t!=='file'){e.value=f[k];}break;}}}})()"
                view.evaluateJavascript(script, null)
            }
        }
    }

    /**
     * The official WebView teardown order, plus the feature-gated renderer terminate.
     * The handle must be captured while the WebView is alive: no WebView method may
     * be called after destroy(), and terminate-after-destroy is undocumented.
     */
    private fun recordRenderProcess(view: WebView) {
        runCatching { renderProcessHandleProvider(view) }.getOrNull()?.let { (process, terminate) ->
            processRegistry.record(process, ownerView = view, terminate = terminate)
        }
    }

    fun releaseRenderer(view: WebView): Throwable? {
        if (releasingView === view || pendingGoneView === view || view in destroyedViews) return null
        if (view !== renderer || view === goneRenderer) {
            // A stale view may share the live view's process. Never terminate it here.
            return destroyDetachedView(view)
        }
        releasingView = view
        // Capture the active handle while the WebView is still attached and live.
        recordRenderProcess(view)
        return try {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            android.util.Log.d("BrowserHost", "releaseRenderer removed-from-parent")
            runCatching { view.stopLoading() }
            runCatching { view.clearHistory() }
            pendingGoneView = view
            val outcome = terminateRenderer(view)
            if (outcome == RendererTerminationOutcome.Requested && pendingGoneView === view) {
                android.util.Log.d("BrowserHost",
                    "renderer destroy deferred to gone-handler")
                armGoneFallback(view)
            } else if (pendingGoneView === view) {
                pendingGoneView = null
                destroyDetachedView(view)?.let { throw it }
                android.util.Log.d("BrowserHost", "releaseRenderer destroy reached")
            }
            null
        } catch (error: Throwable) {
            android.util.Log.w("BrowserHost", "releaseRenderer failed", error)
            error
        } finally {
            releasingView = null
        }
    }

    private fun armGoneFallback(view: WebView) {
        pendingGoneJob?.cancel()
        pendingGoneJob = scope.launch {
            kotlinx.coroutines.delay(2_000)
            if (pendingGoneView === view) {
                android.util.Log.w("BrowserHost",
                    "gone-handler did not fire; destroying the terminated view")
                pendingGoneView = null
                destroyGoneView(view)
            }
        }
    }

    private fun destroyDetachedView(view: WebView): Throwable? {
        if (!destroyedViews.add(view)) return null
        return runCatching {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.destroy()
        }.exceptionOrNull()
    }

    private fun destroyGoneView(view: WebView) {
        destroyDetachedView(view)?.let { android.util.Log.w("BrowserHost", "gone-handler destroy failed", it) }
        android.util.Log.d("BrowserHost", "gone-handler destroy reached")
    }

    private fun terminateRenderer(view: WebView): RendererTerminationOutcome {
        val supported = rendererTerminateSupported()
        if (!supported) {
            android.util.Log.d("BrowserHost", "renderer terminate unavailable")
            return RendererTerminationOutcome.Unsupported
        }
        recordRenderProcess(view)
        val handle = runCatching { renderProcessHandleProvider(view) }.getOrNull()
        val hasAnyHandle = handle != null || processRegistry.liveCount() > 0
        android.util.Log.d("BrowserHost",
            "renderer termination supported=true handle=$hasAnyHandle " +
                "steps=${RendererTerminationPolicy.teardownSteps(true, hasAnyHandle)}")
        val outcome = RendererTerminationPolicy.request(true, hasAnyHandle) {
            val terminatedCount = processRegistry.terminateAll(supported = true)
            val directTerminated = if (terminatedCount == 0 && handle != null) {
                handle.second(handle.first)
            } else false
            terminatedCount > 0 || directTerminated
        }
        android.util.Log.d("BrowserHost",
            "renderer terminate called outcome=$outcome")
        return outcome
    }

    /**
     * Session side only marks the hand-off and clears what must not keep running.
     * The view is not touched here. BrowserHost removes it from composition, then
     * calls onRendererReleased with the actual cleanup lambda.
     */
    fun requestRendererTeardown() {
        uploads.invalidate(rendererFailure ?: BrowserUploads.pageChanged())
        resolvePageModal()
        periodic?.cancel()
        periodic = null
        postLoadBudgetJob?.cancel()
        postLoadBudgetJob = null
        saveActiveSnapshot()
        if (renderer == null) {
            android.util.Log.d("BrowserHost", "teardown request with no renderer; finishing directly")
            processRegistry.terminateAll(rendererTerminateSupported())
            finishRendererTeardown(null)
            return
        }
        rendererEnded.complete(BrowserFailure("browser_renderer_lost", "The page view was released. Try again."))
        val requested = teardown.requestDetach()
        android.util.Log.d("BrowserHost", "requestDetach state=${teardown.state} accepted=$requested")
        if (!requested) {
            android.util.Log.w("BrowserHost",
                "requestDetach refused in state=${teardown.state}; forcing teardownRequested")
            teardown.forceRequestDetach()
        }
        _state.update { it.copy(teardownRequested = true, pageReady = false) }
        armTeardownWatchdog()
        android.util.Log.d("BrowserHost", "teardownRequested published state=${teardown.state}")
        releaseHeadlessAfterTeardown()
    }

    private fun releaseHeadlessAfterTeardown() {
        val view = headlessRenderer ?: return
        if (renderer !== view || !_state.value.teardownRequested) return
        headlessRenderer = null
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        headlessReleaseJob?.cancel()
        headlessReleaseJob = scope.launch(Dispatchers.Main.immediate) {
            if (renderer === view && _state.value.teardownRequested &&
                view !== pendingGoneView && view !== releasingView) {
                onRendererReleased(view) { releaseRenderer(view) }
            }
        }
    }

    private fun setHangValveArmed(armed: Boolean) {
        val request = hangRequests.incrementAndGet()
        val main = Looper.getMainLooper()
        val apply = Runnable {
            if (request != hangRequests.get()) return@Runnable
            if (armed) armHangValve() else disarmHangValve()
        }
        if (Looper.myLooper() === main) apply.run() else Handler(main).post(apply)
    }

    private fun armHangValve() {
        if (hangArmed) return
        val choreographer = Choreographer.getInstance()
        hangArmed = true
        hangValve.reset()
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!hangArmed) return
                if (pageLoading || !_state.value.pageReady) {
                    hangValve.reset()
                } else if (hangValve.onFrame(SystemClock.uptimeMillis())) {
                    hangArmed = false
                    hangCallback = null
                    confirmHangThenStop()
                    return
                }
                if (hangCallback === this) choreographer.postFrameCallback(this)
            }
        }
        hangCallback = callback
        choreographer.postFrameCallback(callback)
    }

    private fun confirmHangThenStop() {
        val view = renderer ?: return
        val url = activeUrl
        val navigation = readerCache.navigationToken
        scope.launch {
            delay(250)
            if (view !== renderer || !_state.value.visible || _state.value.teardownRequested ||
                activeUrl != url || readerCache.navigationToken != navigation) return@launch
            // One late frame can be Rivet's own main-thread work (bitmap sampling, GC).
            // Only stop the renderer when the page itself no longer answers.
            val responsive = withTimeoutOrNull(2_000) {
                try {
                    evaluate(view, "1")
                    true
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            } ?: false
            if (responsive) {
                armHangValve()
                return@launch
            }
            if (view !== renderer || !_state.value.visible || _state.value.teardownRequested) return@launch
            android.util.Log.w("BrowserPaint", "loopback hang confirmed; stopping the renderer")
            _state.update {
                it.copy(loadValveNotice = LOAD_VALVE_NOTICE,
                    notice = LOAD_VALVE_NOTICE,
                    error = LOAD_VALVE_NOTICE)
            }
            requestRendererTeardown()
        }
    }

    private fun disarmHangValve() {
        hangArmed = false
        hangCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        hangCallback = null
        hangValve.reset()
    }

    private fun armTeardownWatchdog() {
        teardownWatchdog?.cancel()
        val held = renderer ?: return
        teardownWatchdog = scope.launch {
            kotlinx.coroutines.delay(2_000)
            if (renderer !== held || !_state.value.teardownRequested) return@launch
            android.util.Log.w("BrowserHost",
                "Renderer did not leave composition within 2s; destroying held view directly")
            forceDestroyed = held
            releaseRenderer(held)?.let {
                android.util.Log.w("BrowserHost", "Direct held-view destroy failed", it)
            }
            finishRendererTeardown(null)
        }
    }

    /**
     * Host side: composition has removed the view. This is the only place that may
     * destroy it. The sequencer is advanced Released -> Destroyed around cleanup.
     */
    fun onRendererReleased(view: WebView, cleanup: () -> Throwable?) {
        android.util.Log.d("BrowserHost", "onRelease entry state=${teardown.state} stale=${view !== renderer}")
        if (view === forceDestroyed) {
            forceDestroyed = null
            android.util.Log.d("BrowserHost", "onRelease after direct destroy; cleanup already performed")
            return
        }
        if (view !== renderer) {
            // A stale AndroidView must still not leak; clean it, but do not let it
            // clear the live session's state.
            val failure = cleanup()
            if (goneRenderer === view) goneRenderer = null
            if (headlessRenderer === view) headlessRenderer = null
            android.util.Log.d("BrowserHost",
                "onRelease stale branch cleanup=${failure == null}")
            if (failure != null) android.util.Log.w("BrowserHost", "Stale renderer cleanup failed", failure)
            return
        }
        if (teardown.state == RendererTeardown.State.Live) teardown.requestDetach()
        val released = teardown.release()
        android.util.Log.d("BrowserHost", "onRelease release accepted=$released state=${teardown.state}")
        if (!released) {
            val failure = cleanup()
            android.util.Log.d("BrowserHost", "onRelease out-of-order cleanup=${failure == null}")
            finishRendererTeardown(failure ?: IllegalStateException("renderer released out of order"))
            return
        }
        val failure = cleanup()
        android.util.Log.d("BrowserHost", "onRelease cleanup=${failure == null}")
        if (!teardown.destroy()) {
            finishRendererTeardown(IllegalStateException("renderer could not reach Destroyed"))
            return
        }
        android.util.Log.d("BrowserHost", "onRelease destroy reached")
        finishRendererTeardown(failure)
    }

    private fun finishRendererTeardown(failure: Throwable?) {
        uploads.invalidate(rendererFailure ?: BrowserUploads.pageChanged())
        historyView = null
        teardownWatchdog?.cancel()
        teardownWatchdog = null
        android.util.Log.d("BrowserHost", "finishRendererTeardown failure=${failure != null}")
        scrollLayoutListener = null
        renderer?.let { releasedRenderer = java.lang.ref.WeakReference(it) }
        val processGone = goneRenderer != null
        if (headlessRenderer === renderer) headlessRenderer = null
        headlessAttachJob?.cancel()
        headlessAttachJob = null
        renderer = null
        goneRenderer = null
        commitProbe?.cancel()
        commitProbe = null
        pageLoading = false
        startedLocation = null
        requestedGet = null
        mainGet = null
        humanEditedPage = false
        viewportY = null
        readerSampleJob?.cancel()
        readerSampleJob = null
        paintWatchdogJob?.cancel()
        paintWatchdogJob = null
        paintRecoveryJob?.cancel()
        paintRecoveryJob = null
        lastPaintedFrame = null
        baselineOwnPss = 0L
        baselineAvailMem = 0L
        lastOwnGrowthBytes = 0L
        observedBrowserBytes = 0L
        rendererReady?.completeExceptionally(rendererFailure ?: BrowserFailure("browser_renderer_lost",
            "The page view closed before it was ready. Try again."))
        rendererReady = null
        periodic?.cancel()
        periodic = null
        postLoadBudgetJob?.cancel()
        postLoadBudgetJob = null
        // A gone callback covers one view, not every process the session has tracked.
        if (!processGone) processRegistry.terminateAll(rendererTerminateSupported())
        val message = failure?.let { "The browser view could not be closed cleanly." }
        val restart = if (failure == null) currentRestart() else null
        if (restart == null) {
            pendingRestart?.finished?.complete(false)
            pendingRestart = null
        }
        _state.update {
            val combined = listOfNotNull(it.error, message).distinct().joinToString(" ")
            it.copy(teardownRequested = false, rendererVisible = false,
                watchVisible = restart != null && it.watchVisible,
                pageReady = false, mode = BrowserMode.Reader, budgetCloseAction = false,
                agentRendererUse = restart?.agentUse == true,
                error = combined.ifBlank { null })
        }
        if (failure != null) android.util.Log.w("BrowserHost", "Renderer cleanup failed", failure)
        resumeVisibleRestart()
    }

    private fun resumeVisibleRestart() {
        val state = _state.value
        if (appBackgrounded || !state.visible || state.teardownRequested || restartJob?.isActive == true) return
        val restart = currentRestart()?.takeUnless { it.restoring } ?: return
        restartJob = scope.launch {
            try {
                actionLock.withLock {
                    if (pendingRestart === restart && !appBackgrounded && _state.value.visible) restartRenderer(restart)
                }
            } catch (failure: BrowserFailure) {
                if (restart.page == recoveryPage()) showError(failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                if (restart.page == recoveryPage()) showError(BrowserFailure("browser_renderer_unavailable"))
            }
        }
    }

    private fun recoveryPage(): RecoveryPage? {
        val window = activeWindowId ?: return null
        val state = _state.value
        return RecoveryPage(backend.current.value, projectKey, window, activeUrl,
            runProgress.value?.marker, state.watchSessionId, recoveryEpoch.get())
    }

    private fun currentRestart(): RendererRestart? {
        val restart = pendingRestart ?: return null
        val page = recoveryPage() ?: return null
        if (page == restart.page) return restart
        // Only a dormant location survives a turn boundary, never an action or an active restore.
        if (!restart.idle || restart.restoring || page.chat == null ||
            restart.page.copy(run = page.run) != page) return null
        restart.finished.complete(false)
        return RendererRestart(page, restart.scrollY, holdsBrowser(), idle = true).also { pendingRestart = it }
    }

    private fun prepareRestart(cause: String = "paint"): Boolean {
        fun decision(reason: String, allowed: Boolean = false): Boolean {
            android.util.Log.d("BrowserHost", "recovery=$reason cause=$cause")
            return allowed
        }
        val page = recoveryPage() ?: return decision("no_window")
        val state = _state.value
        val run = runProgress.value
        if (pendingRestart != null) return decision("already_restarting")
        if (!page.selection.builtIn || state.readerMode || textPage != null ||
            state.modal != null || state.downloadPrompt != null) return decision("ownership")
        val observed = mainGet
        if (observed == null || observed.view !== renderer || observed.url != page.url ||
            observed.humanInput != humanInput.get()) return decision("get_unproven")
        if (!state.pageReady || pageLoading || resetNativeHistoryOnFinish || historyView != null ||
            pageFinished != null || pendingMainFrameError != null ||
            state.url != page.url || windows[page.window]?.currentUrl != page.url) return decision("navigation")
        if (humanEditedPage || unsafeNavigation || !RecoveryUrl.allowed(page.url)) return decision("unsafe")
        if (!anonymousRecovery(page.url)) return decision("anonymous_unproven")
        if (!restartLimit.admit(page.window, SystemClock.elapsedRealtime())) return decision("limit")
        val y = viewportY ?: windows[page.window]?.scrollY ?: 0
        pendingRestart = RendererRestart(page, y, holdsBrowser(), idle = run == null || run.activeTools == 0)
        navigateReader()
        elementRefs = emptyList()
        pendingSnapshotRestore = null
        rotationScroll.clear()
        return decision(if (state.visible && !appBackgrounded) "visible" else "deferred", allowed = true)
    }

    private fun anonymousRecovery(url: String): Boolean = RecoveryUrl.publicDocument(url) &&
        runCatching { CookieManager.getInstance().getCookie(url).isNullOrEmpty() }.getOrDefault(false)

    private fun markPageAction() {
        humanInput.incrementAndGet()
        humanEditedPage = true
        mainGet = null
        requestedGet = null
    }

    private fun captchaUrlNow(): String? =
        listOf(activeUrl, _state.value.url, textPage?.document?.url)
            .firstOrNull { BrowserSearchPolicy.isCaptchaUrl(it) }

    private fun changedDuringRecovery(): BrowserFailure =
        captchaUrlNow()?.let(BrowserSearchPolicy::captchaFailure) ?: BrowserFailure("browser_page_changed",
            "The page or session changed during recovery. Check the current page before continuing.")

    private fun rejectsRecoveryLocation(url: String?, starting: Boolean = false): Boolean {
        val restore = pendingRestart?.takeIf { it.restoring } ?: return false
        val expected = restore.page.url
        if (!unsafeNavigation && (url == expected || starting && url == expected.substringBefore('#'))) return false
        unsafeNavigation = true
        pageFinished?.completeExceptionally(changedDuringRecovery())
        return true
    }

    private fun requireRestart(restart: RendererRestart) {
        if (restart !== pendingRestart || restart.page != recoveryPage() || unsafeNavigation ||
            !anonymousRecovery(restart.page.url)) {
            throw changedDuringRecovery()
        }
    }

    private suspend fun restartRenderer(restart: RendererRestart) = withContext(Dispatchers.Main.immediate) {
        requireRestart(restart)
        restart.restoring = true
        val death = unreportedDeath.get()
        try {
            val view = ensureRenderer(showWatch = _state.value.watchVisible,
                agentAction = restart.agentUse || holdsBrowser(), recovery = restart)
            requireRestart(restart)
            navigateReader()
            loadForInteraction(view, restart.page.url, waitForExistingLoad = true, recovery = restart)
            requireRenderer(view)
            requireRestart(restart)
            pendingMainFrameError?.let { throw it }
            if (!_state.value.pageReady || view.url != restart.page.url) throw changedDuringRecovery()
            unreportedDeath.compareAndSet(death, null)
            restoredNavigation = readerCache.navigationToken
            _state.update {
                it.copy(error = null, errorRetry = false, chatBrowserError = null,
                    notice = null, loadValveNotice = null)
            }
            android.util.Log.d("BrowserHost", "recovery=ready")
            restart.finished.complete(true)
        } catch (failure: BrowserFailure) {
            android.util.Log.d("BrowserHost", "recovery=failed reason=${failure.code}")
            if (failure.code == "browser_page_changed" && unsafeNavigation &&
                pendingRestart === restart && renderer != null && !_state.value.teardownRequested) {
                failRenderer(failure)
            }
            // Defer to a future read after pressure eases; never spin or bypass the memory governor.
            if (failure.code == "browser_renderer_blocked" && pendingRestart === restart &&
                restart.page == recoveryPage() && renderer == null) {
                pendingRestart = RendererRestart(restart.page, restart.scrollY, restart.agentUse, restart.idle)
            }
            throw failure
        } finally {
            if (pendingRestart === restart) pendingRestart = null
            restart.finished.complete(false)
        }
    }

    private fun onDownloadRequested(url: String, disposition: String?, mime: String?, length: Long) {
        if (!BrowserDownloadPolicy.isSupportedDownloadUrl(url)) {
            _state.update { it.copy(error = "Only http:// and https:// downloads are supported.") }
            return
        }
        val name = BrowserDownloadPolicy.extractFileName(disposition, url)
        val size = length.coerceAtLeast(0)
        val metered = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
        if (BrowserDownloadPolicy.asksFirst(size, metered)) {
            _state.update { it.copy(downloadPrompt = BrowserDownloadPrompt(url, name, size, true)) }
        } else {
            enqueueDownload(BrowserDownloadPrompt(url, name, size, metered))
        }
    }

    private fun enqueueDownload(prompt: BrowserDownloadPrompt) {
        if (!BrowserDownloadPolicy.isSupportedDownloadUrl(prompt.url)) {
            _state.update { it.copy(error = "Only http:// and https:// downloads are supported.") }
            return
        }
        val safeName = BrowserDownloadPolicy.sanitizeFileName(prompt.fileName)
        runCatching {
            val request = DownloadManager.Request(Uri.parse(prompt.url))
                .setTitle(safeName)
                .setDescription("Downloaded by Rivet's browser")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, safeName)
            (app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            _state.update { it.copy(notice = "Downloading $safeName (${prompt.sizeBytes / 1024}KB).") }
        }.onFailure {
            _state.update { state -> state.copy(error = "The download could not start.") }
        }
    }

}

data class BrowserShot(
    val path: String,
    val width: Int,
    val height: Int,
    val mime: String = "image/webp",
    val canvasCount: Int = 0,
    val canvasesCaptured: Int = 0,
    val canvasWarning: String? = null,
    val framesRequested: Int = 0,
    val framesRendered: Int = 0,
    val frozen: Boolean = false,
    val devicePixelRatio: Double = 0.0,
    val cssViewportWidth: Int = 0,
    val cssViewportHeight: Int = 0,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val projectPath: String? = null,
)

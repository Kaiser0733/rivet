package com.kaiser.rivet.browser.companion.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams
import com.kaiser.rivet.browser.companion.BrowserActivity
import com.kaiser.rivet.browser.companion.BrowserChrome
import com.kaiser.rivet.browser.companion.BrowserSurface
import com.kaiser.rivet.browser.companion.ManualBrowser
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.system.exitProcess
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController

// The companion is its own application. The bridge may open a headless session before any window exists.
internal class GeckoBrowserEngine(private val context: Context) : BrowserSurface, AgentBrowserPort {
    private lateinit var browser: ManualBrowser
    private lateinit var downloads: HumanDownloads
    private val main = Handler(Looper.getMainLooper())
    private val encoder = Executors.newSingleThreadExecutor()
    private val agentBridge = GeckoAgentBridge(main)
    private var runtime: GeckoRuntime? = null
    private var view: GeckoView? = null
    private var chrome: BrowserChrome? = null
    private var pane: GeckoBrowserDelegates? = null
    private var foreground = false
    private var closing = false
    private var failed = false
    private var respawning = false

    override val available get() = !failed && !closing
    override val resident get() = runtime != null || failed

    override fun bind(browser: ManualBrowser) {
        this.browser = browser
        downloads = HumanDownloads(context, browser)
    }

    override fun attach(activity: Activity, chrome: BrowserChrome) {
        this.chrome = chrome
        if (closing) {
            activity.finishAndRemoveTask()
            return
        }
        downloads.attach(chrome)
        val current = pane ?: return
        if (!safely { display(current.session) }) browser.rendererLost(current.visit)
    }

    private fun display(session: GeckoSession) {
        val screen = checkNotNull(chrome)
        val renderer = GeckoView(screen.context)
        view = renderer
        renderer.isSaveEnabled = false
        renderer.setAutofillEnabled(false)
        renderer.setSession(session)
        check(available && view === renderer)
        screen.viewport.addView(renderer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        session.setActive(true)
        runtime?.webExtensionController?.setTabActive(session, true)
    }

    private fun removeView() {
        val renderer = view
        view = null
        try {
            renderer?.releaseSession()
        } finally {
            chrome?.viewport?.removeAllViews()
        }
    }

    override fun detach() {
        downloads.detach()
        pane?.dismissPermission()
        val removed = safely { removeView() }
        chrome = null
        if (!removed) browser.off()
    }

    override fun visible(value: Boolean) {
        if (!value) pane?.dismissPermission()
        foreground = value
        val current = pane ?: return
        if (!safely { current.session.setActive(browser.sessionActive) }) browser.rendererLost(current.visit)
    }

    private fun applyFingerprint() {
        if (closing || failed || runtime == null) return
        agentBridge.eval(GeckoFingerprint.script(), true) {}
    }

    private fun runtime(): GeckoRuntime {
        runtime?.let { return it }
        val policy = GeckoRuntimeSettings.Builder()
            .configFilePath("")
            .debugLogging(false)
            .remoteDebuggingEnabled(false)
            .pauseForDebugger(false)
            .consoleOutput(false)
            .aboutConfigEnabled(false)
            .loginAutofillEnabled(false)
            .creditCardSecurityCodeEnabled(false)
            .extensionsWebAPIEnabled(false)
            .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
            .setLnaEnabled(true)
            .setLnaBlocking(true)
            .contentBlocking(GeckoFingerprint.contentBlocking())
            .locales(GeckoFingerprint.locales())
            .build()
        val engine = GeckoRuntime.create(context, policy)
        runtime = engine
        engine.delegate = GeckoRuntime.Delegate { runtimeStopped() }
        agentBridge.install(engine)
        with(engine.settings) {
            check(configFilePath == "" && !remoteDebuggingEnabled && !consoleOutputEnabled)
            check(!pauseForDebuggerEnabled && !aboutConfigEnabled && !loginAutofillEnabled)
            check(!extensionsWebAPIEnabled && allowInsecureConnections == GeckoRuntimeSettings.HTTPS_ONLY)
            check(lnaEnabled == true && lnaBlocking == true)
            check(contentBlocking.cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
        }
        return engine
    }

    private fun runtimeStopped() {
        agentBridge.shutdown()
        if (closing) return finishProcess()
        // Gecko cannot restart in this process. Keep the shell even if Android is reattaching the activity.
        failed = true
        runtime = null
        val old = pane
        pane = null
        safely { old?.dispose() }
        safely { removeView() }
        val visit = browser.live
        if (visit != null) browser.rendererLost(visit) else browser.changed()
    }

    override fun openBlank(visit: TabVisit): Boolean {
        if (!available || pane != null || !browser.sessionActive) return false
        val opened = safely {
            val engine = runtime()
            check(available)
            val session = GeckoSession(GeckoFingerprint.sessionSettings())
            val delegates = GeckoBrowserDelegates(
                session, visit, browser, downloads,
                current = { pane?.visit === visit && !closing },
                screen = { chrome.takeIf { foreground } },
                afterLoad = ::applyFingerprint,
            )
            pane = delegates
            delegates.install()
            session.open(engine)
            check(available && pane === delegates)
            if (chrome != null) {
                display(session)
                check(available && pane === delegates)
            } else {
                session.setActive(true)
                engine.webExtensionController.setTabActive(session, true)
            }
        }
        if (!opened) {
            failed = true
            release(visit)
        }
        return opened
    }

    override fun release(visit: TabVisit): Boolean {
        val old = pane ?: return true
        if (old.visit !== visit) return false
        val ok = safely {
            old.dispose()
            runCatching { runtime?.webExtensionController?.setTabActive(old.session, false) }
            removeView()
            if (old.session.isOpen) old.session.close()
            check(!old.session.isOpen)
        }
        if (ok) pane = null
        return ok
    }

    override fun navigate(load: Load, command: Navigation): Boolean {
        val current = pane ?: return false
        if (load.visit !== current.visit || !browser.sessionActive || closing) return false
        return safely { current.navigate(load, command) }
    }

    override fun cancelLoad(visit: TabVisit) {
        pane?.takeIf { it.visit === visit }?.let { safely { it.session.stop() } }
    }

    override fun drainInput(completed: () -> Unit) {
        view?.clearFocus()
        main.post { completed() }
    }

    override fun result(code: Int, data: Intent?) = downloads.result(code, data)

    override fun evalJs(script: String, mainWorld: Boolean, completed: (String?) -> Unit) {
        evalJsOutcome(script, mainWorld) { outcome ->
            completed((outcome as? EvalOutcome.Value)?.text)
        }
    }

    override fun evalJsOutcome(script: String, mainWorld: Boolean, completed: (EvalOutcome) -> Unit) {
        if (closing || failed) {
            completed(EvalOutcome.Failed("renderer_unresponsive", "Rivet Browser engine is stopped."))
            return
        }
        if (pane == null) {
            completed(EvalOutcome.Failed("renderer_unresponsive", "No active browser tab is open."))
            return
        }
        if (browser.notice == ManualBrowser.Notice.PRIVATE) {
            completed(EvalOutcome.Failed("browser_private_tab", "This page in Rivet Browser is private."))
            return
        }
        runtime?.let { agentBridge.reconnectIfNeeded(it) }
        agentBridge.evalOutcome(script, mainWorld, completed = completed)
    }

    override fun probeBridge(completed: (Boolean, String?) -> Unit) {
        if (closing || failed) {
            completed(false, "Rivet Browser engine is stopped.")
            return
        }
        if (pane == null) {
            completed(false, "No active browser tab is open.")
            return
        }
        if (browser.notice == ManualBrowser.Notice.PRIVATE) {
            completed(false, "This page is private.")
            return
        }
        runtime?.let { agentBridge.reconnectIfNeeded(it) }
        agentBridge.evalOutcome("(function(){return 'rivet_ok'})()", false, timeoutMs = 2_000L) { outcome ->
            when (outcome) {
                is EvalOutcome.Value -> completed(true, null)
                is EvalOutcome.Failed -> completed(false, outcome.detail)
            }
        }
    }

    override fun respawnRenderer(completed: (Boolean) -> Unit) {
        if (closing || failed || respawning) {
            completed(false)
            return
        }
        val old = pane ?: return completed(false)
        val engine = runtime ?: return completed(false)
        val lastUrl = if (browser.notice == ManualBrowser.Notice.PRIVATE) null else browser.address
        respawning = true
        val ok = safely {
            old.dispose()
            runCatching { engine.webExtensionController.setTabActive(old.session, false) }
            removeView()
            if (old.session.isOpen) old.session.close()
            pane = null
            if (closing || failed) return@safely
            // Keep GeckoRuntime and its profile intact so signed-in sessions survive.
            agentBridge.reconnectIfNeeded(engine)
            val session = GeckoSession(GeckoFingerprint.sessionSettings())
            val delegates = GeckoBrowserDelegates(
                session, old.visit, browser, downloads,
                current = { pane?.visit === old.visit && !closing },
                screen = { chrome.takeIf { foreground } },
                afterLoad = ::applyFingerprint,
            )
            pane = delegates
            delegates.install()
            session.open(engine)
            if (chrome != null) display(session)
            else {
                session.setActive(true)
                engine.webExtensionController.setTabActive(session, true)
            }
            if (!lastUrl.isNullOrBlank()) session.loadUri(lastUrl)
        }
        respawning = false
        completed(ok && !closing && pane != null)
    }

    override fun keyEvent(keyCode: Int, metaState: Int, action: String, holdMs: Int, completed: (Boolean) -> Unit) {
        val renderer = view
        if (renderer == null) {
            val key = when (keyCode) {
                66 -> "Enter"; 67 -> "Backspace"; 9 -> "Tab"; 4 -> "Escape"; 21 -> "ArrowLeft"
                22 -> "ArrowRight"; 19 -> "ArrowUp"; 20 -> "ArrowDown"; else -> null
            }
            if (key == null) return completed(false)
            val script = """(() => {
                const target = document.activeElement || document.body;
                if (!target) return false;
                const init = { key: '$key', bubbles: true, cancelable: true };
                const down = new KeyboardEvent('keydown', init);
                target.dispatchEvent(down);
                if (key === 'Enter' && target.form && !down.defaultPrevented) target.form.requestSubmit();
                if (key === 'Backspace' && 'value' in target && !down.defaultPrevented) {
                    const start = target.selectionStart ?? target.value.length;
                    const end = target.selectionEnd ?? start;
                    if (start === end && start > 0) target.value = target.value.slice(0, start - 1) + target.value.slice(end);
                    target.dispatchEvent(new Event('input', { bubbles: true }));
                }
                target.dispatchEvent(new KeyboardEvent('keyup', init));
                return true;
            })()"""
            agentBridge.eval(script, true) { completed(it != null) }
            return
        }
        val downTime = SystemClock.uptimeMillis()
        fun event(kind: Int, at: Long) = KeyEvent(downTime, at, kind, keyCode, 0, metaState, -1, 0, 0)
        fun send(kind: Int) = runCatching {
            renderer.dispatchKeyEvent(event(kind, SystemClock.uptimeMillis()))
        }.isSuccess
        when (action) {
            "down" -> completed(send(KeyEvent.ACTION_DOWN))
            "up" -> completed(send(KeyEvent.ACTION_UP))
            else -> {
                if (!send(KeyEvent.ACTION_DOWN)) completed(false)
                else main.postDelayed({
                    send(KeyEvent.ACTION_UP)
                    completed(true)
                }, holdMs.coerceAtLeast(10).toLong())
            }
        }
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, completed: (Boolean) -> Unit) {
        val renderer = view
        if (renderer == null) {
            val script = """(() => {
                const dx = (${x1} - ${x2}) / 1000 * (window.innerWidth || 0);
                const dy = (${y1} - ${y2}) / 1000 * (window.innerHeight || 0);
                window.scrollBy(dx, dy);
                return true;
            })()"""
            agentBridge.eval(script, true) { completed(it != null) }
            return
        }
        if (renderer.width <= 0 || renderer.height <= 0) return completed(false)
        val startX = x1.coerceIn(0, 1000) * renderer.width / 1000f
        val startY = y1.coerceIn(0, 1000) * renderer.height / 1000f
        val endX = x2.coerceIn(0, 1000) * renderer.width / 1000f
        val endY = y2.coerceIn(0, 1000) * renderer.height / 1000f
        val downTime = SystemClock.uptimeMillis()
        fun touch(action: Int, fraction: Float) {
            val now = SystemClock.uptimeMillis()
            val px = startX + (endX - startX) * fraction
            val py = startY + (endY - startY) * fraction
            val event = MotionEvent.obtain(downTime, now, action, px, py, 0)
            try {
                renderer.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        runCatching { touch(MotionEvent.ACTION_DOWN, 0f) }
        for (step in 1..6) {
            main.postDelayed({ runCatching { touch(MotionEvent.ACTION_MOVE, step / 6f) } }, step * 20L)
        }
        main.postDelayed({
            runCatching { touch(MotionEvent.ACTION_UP, 1f) }
            completed(true)
        }, 160L)
    }

    override fun screenshot(maxWidth: Int, completed: (AgentShot?) -> Unit) {
        val session = pane?.session ?: return completed(null)
        if (!session.isOpen) return completed(null)
        val renderer = view
        if (renderer != null && renderer.width > 0 && renderer.height > 0) {
            val result = runCatching { renderer.capturePixels() }.getOrElse { return completed(null) }
            result.accept({ bitmap ->
                if (bitmap == null) {
                    completed(null)
                    return@accept
                }
                encoder.execute {
                    val shot = encodeShot(bitmap, maxWidth)
                    main.post { completed(shot) }
                }
            }, {
                completed(null)
            })
            return
        }
        val display = runCatching { session.acquireDisplay() }.getOrNull() ?: return completed(null)
        var released = false
        fun release() {
            if (released) return
            released = true
            runCatching { session.releaseDisplay(display) }
        }
        val result = runCatching { display.capturePixels() }.getOrElse { release(); return completed(null) }
        result.accept({ bitmap ->
            release()
            if (bitmap == null) {
                completed(null)
                return@accept
            }
            encoder.execute {
                val shot = encodeShot(bitmap, maxWidth)
                main.post { completed(shot) }
            }
        }, {
            release()
            completed(null)
        })
    }

    private fun encodeShot(bitmap: Bitmap, maxWidth: Int): AgentShot? = try {
        val ratio = minOf(1f, maxWidth.toFloat() / bitmap.width.coerceAtLeast(1))
        val scaled = if (ratio < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
                (bitmap.height * ratio).roundToInt().coerceAtLeast(1), true)
        } else bitmap
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.WEBP, 78, out)
            out.toByteArray()
        }
        val w = scaled.width
        val h = scaled.height
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        if (bytes.isEmpty() || bytes.size > 120 * 1024) null
        else AgentShot(w, h, Base64.encodeToString(bytes, Base64.NO_WRAP))
    } catch (_: Exception) {
        runCatching { bitmap.recycle() }
        null
    }

    override fun clearSiteData(completed: (Boolean) -> Unit) {
        val engine = runtime ?: return completed(false)
        runCatching {
            engine.storageController.clearData(StorageController.ClearFlags.ALL).accept({ completed(true) }, { completed(false) })
        }.onFailure { completed(false) }
    }

    override fun viewportSize(): Pair<Int, Int> =
        view?.let { if (it.width > 0 && it.height > 0) it.width to it.height else null } ?: (0 to 0)

    override fun shutdown() {
        if (closing) return
        closing = true
        agentBridge.shutdown()
        pane?.let { release(it.visit) }
        downloads.shutdown()
        encoder.shutdownNow()
        (chrome?.context as? BrowserActivity)?.finishAndRemoveTask()
        val engine = runtime ?: return finishProcess()
        // Gecko cannot restart in this process. Never stop Rivet or clear the browser profile.
        main.postDelayed({ finishProcess() }, 10_000)
        if (!safely { engine.shutdown() }) finishProcess()
    }

    private fun finishProcess() {
        (chrome?.context as? BrowserActivity)?.finishAndRemoveTask()
        exitProcess(0)
    }

    private inline fun safely(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }
}

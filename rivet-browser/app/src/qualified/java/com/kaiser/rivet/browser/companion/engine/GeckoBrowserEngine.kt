package com.kaiser.rivet.browser.companion.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams
import com.kaiser.rivet.browser.companion.BrowserActivity
import com.kaiser.rivet.browser.companion.BrowserChrome
import com.kaiser.rivet.browser.companion.BrowserSurface
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.control.BrowserPage
import kotlin.system.exitProcess
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

// The companion is its own application. Only the human surface can create an engine or a session.
internal class GeckoBrowserEngine(private val context: Context) : BrowserSurface {
    private lateinit var browser: ManualBrowser
    private lateinit var downloads: HumanDownloads
    private val main = Handler(Looper.getMainLooper())
    private var runtime: GeckoRuntime? = null
    private var view: GeckoView? = null
    private var chrome: BrowserChrome? = null
    private var pane: GeckoBrowserDelegates? = null
    private var foreground = false
    private var closing = false
    private var failed = false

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
        session.setActive(foreground)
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
        if (!safely { current.session.setActive(value) }) browser.rendererLost(current.visit)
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
            .build()
        val engine = GeckoRuntime.create(context, policy)
        runtime = engine
        engine.delegate = GeckoRuntime.Delegate { runtimeStopped() }
        with(engine.settings) {
            check(configFilePath == "" && !remoteDebuggingEnabled && !consoleOutputEnabled)
            check(!pauseForDebuggerEnabled && !aboutConfigEnabled && !loginAutofillEnabled)
            check(!extensionsWebAPIEnabled && allowInsecureConnections == GeckoRuntimeSettings.HTTPS_ONLY)
            check(lnaEnabled == true && lnaBlocking == true)
        }
        return engine
    }

    private fun runtimeStopped() {
        if (closing || !foreground || chrome == null) return finishProcess()
        // Gecko invalidates all sessions on shutdown. Keep the visible shell, never replay a load.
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
        if (!available || !foreground || chrome == null || pane != null || !browser.manual) return false
        val opened = safely {
            val engine = runtime()
            check(available)
            val session = GeckoSession()
            val delegates = GeckoBrowserDelegates(
                session, visit, browser, downloads,
                current = { pane?.visit === visit && !closing },
                screen = { chrome.takeIf { foreground } }
            )
            pane = delegates
            delegates.install()
            session.open(engine)
            check(available && pane === delegates)
            display(session)
            check(available && pane === delegates)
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
            removeView()
            if (old.session.isOpen) old.session.close()
            check(!old.session.isOpen)
        }
        if (ok) pane = null
        return ok
    }

    override fun navigate(load: Load, command: Navigation): Boolean {
        val current = pane ?: return false
        if (load.visit !== current.visit || !foreground || !browser.manual || closing) return false
        return safely { current.navigate(load, command) }
    }

    override fun cancelLoad(visit: TabVisit) {
        pane?.takeIf { it.visit === visit }?.let { safely { it.session.stop() } }
    }

    override fun drainInput(completed: () -> Unit) {
        view?.clearFocus()
        main.post { completed() }
    }

    override fun freshPublicView(visit: TabVisit, completed: (BrowserPage?) -> Unit) = completed(null)

    override fun result(code: Int, data: Intent?) = downloads.result(code, data)

    override fun shutdown() {
        if (closing) return
        closing = true
        pane?.let { release(it.visit) }
        downloads.shutdown()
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

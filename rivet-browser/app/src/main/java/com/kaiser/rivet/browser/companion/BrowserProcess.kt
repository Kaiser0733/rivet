package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserControl.Owner
import com.kaiser.rivet.browser.companion.control.Revocation
import com.kaiser.rivet.browser.companion.engine.AgentBrowserPort
import com.kaiser.rivet.browser.companion.engine.BrowserProfileStore
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort

internal interface BrowserSurface : ManualBrowserPort {
    fun bind(browser: ManualBrowser) {}
    fun attach(activity: Activity, chrome: BrowserChrome) {}
    fun detach() {}
    fun visible(value: Boolean) {}
    fun result(code: Int, data: Intent?) {}
    fun shutdown() {}
}

// The bridge channel keeps the browser process reachable before any Activity window exists.
internal object BrowserProcess {
    val control = BrowserControl().apply { hold(false) }
    val bridgeEnabled get() = BROWSER_BRIDGE

    private var state: State? = null

    fun ensureState(context: Context): State {
        val app = context.applicationContext
        return state ?: State(app, control, createBrowser(app)).also {
            state = it
            app.registerComponentCallbacks(it)
        }
    }

    fun makeDriver(channel: java.util.UUID, state: State): CompanionAgentDriver =
        CompanionAgentDriver(channel, control, state.browser, state.surface as? AgentBrowserPort)

    fun drainRevocation(ticket: Revocation) {
        Handler(Looper.getMainLooper()).post {
            val current = state
            if (current != null) current.browser.drainRevocation(ticket) else control.fenced(ticket)
        }
    }

    fun open(activity: BrowserActivity): BrowserChrome =
        ensureState(activity.applicationContext).attach(activity)

    fun visible(chrome: BrowserChrome, value: Boolean) = bound(chrome)?.visible(value)
    fun result(chrome: BrowserChrome, code: Int, data: Intent?) = bound(chrome)?.surface?.result(code, data)
    fun detach(chrome: BrowserChrome) = bound(chrome)?.detach()
    private fun bound(chrome: BrowserChrome) = state?.takeIf { it.chrome === chrome }

    internal class State(
        context: Context,
        control: BrowserControl,
        val surface: BrowserSurface
    ) : ComponentCallbacks2 {
        private val appContext = context.applicationContext
        private val memory = context.getSystemService(ActivityManager::class.java)
        private val store = BrowserProfileStore(context.noBackupFilesDir)
        private var layout = store.read()
        private val handler = Handler(Looper.getMainLooper())
        val browser = ManualBrowser(control, surface, layout, visibleToAndroid = ::visibleToAndroid)
        private val clock = Runnable { browser.checkIdle() }
        var chrome: BrowserChrome? = null
        private var stopped = false

        init {
            surface.bind(browser)
            browser.changed = ::refresh
        }

        fun attach(activity: Activity): BrowserChrome {
            if (chrome != null) detach()
            val view = BrowserChrome(activity, browser)
            chrome = view
            browser.changed = ::refresh
            surface.attach(activity, view)
            refresh()
            return view
        }

        fun visible(value: Boolean) {
            if (stopped) return
            // Foreground entry wins over an idle callback that hasn't run yet.
            browser.activity(value)
            surface.visible(value)
        }

        fun detach() {
            chrome?.detach()
            surface.detach()
            chrome = null
            visible(false)
        }

        override fun onConfigurationChanged(newConfig: Configuration) {}

        @Deprecated("Legacy Android memory signal")
        override fun onLowMemory() = pressure()

        override fun onTrimMemory(level: Int) {
            // Android can send BACKGROUND on Home. A live document can't be rebuilt without a request.
            val runningCritical = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL until
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
            val critical = runningCritical || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
            val disposable = chrome == null && browser.address == null
            if (critical || disposable && level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                // A startup trim can arrive after the load, or before the user even hits Go.
                if (chrome != null && browser.foreground && browser.manual && memoryRecovered()) return
                pressure()
            }
        }

        private fun pressure() {
            if (stopped) return
            if (chrome != null && browser.foreground && browser.chrome.owner == Owner.USER) {
                // Full shutdown exits this process. Discard only the expensive page while
                // visible; an explicit Turn off remains available if the engine cannot restart.
                browser.discardForMemory()
            } else {
                browser.off(pressure = true)
            }
        }

        private fun visibleToAndroid(): Boolean {
            val info = ActivityManager.RunningAppProcessInfo()
            return try {
                ActivityManager.getMyMemoryState(info)
                info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                    info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            } catch (_: RuntimeException) {
                false
            }
        }

        private fun memoryRecovered(): Boolean {
            val info = ActivityManager.MemoryInfo()
            return try {
                memory?.getMemoryInfo(info)
                !info.lowMemory && info.threshold > 0 && info.availMem > info.threshold
            } catch (_: RuntimeException) {
                false
            }
        }

        private fun refresh() {
            handler.removeCallbacks(clock)
            val next = browser.layout()
            if (next.selected != layout?.selected || next.count != layout?.count) {
                val saved = store.save(next)
                if (saved) layout = next
                chrome?.warnLayout(!saved)
            }
            chrome?.render()
            if (stopped) return
            if (browser.chrome.owner == Owner.OFF) {
                stopped = true
                BrowserWarm.stop(appContext)
                surface.shutdown()
                return
            }
            browser.remaining()?.let { handler.postDelayed(clock, it) }
        }
    }
}

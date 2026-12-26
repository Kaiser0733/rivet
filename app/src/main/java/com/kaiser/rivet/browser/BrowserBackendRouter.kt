package com.kaiser.rivet.browser

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class BrowserBackend { BUILT_IN, COMPANION, DISABLED }

/** A new ticket replaces every old grant, even after a round trip to the same engine. */
internal class BrowserSelection(val backend: BrowserBackend) {
    val builtIn get() = backend == BrowserBackend.BUILT_IN
}

internal class BrowserBackendRouter(
    initial: BrowserBackend,
    private val save: suspend (BrowserBackend) -> Boolean,
    private val probe: suspend () -> BrowserLink,
    private val closeSessions: suspend () -> Boolean,
) {
    private val selection = MutableStateFlow(BrowserSelection(initial))
    val current = selection.asStateFlow()
    private val operations = Mutex()
    private var active = 0

    @Synchronized
    internal fun enter(ticket: BrowserSelection = current.value) {
        if (ticket !== current.value || !ticket.builtIn) throw BrowserFailure(
            "browser_backend_changed", "The built-in browser is off or changed. Nothing was retried.")
        active++
    }

    /** Companion tool calls hold active-work slots without granting access to the built-in WebView. */
    @Synchronized
    internal fun enterForSelectedBackend(ticket: BrowserSelection = current.value) {
        if (ticket !== current.value || ticket.backend == BrowserBackend.DISABLED) throw BrowserFailure(
            "browser_backend_changed", "The selected browser changed or browsing is off. Nothing was retried.")
        active++
    }

    @Synchronized
    internal fun leave() { check(active > 0); active-- }

    @Synchronized
    private fun pause(): Boolean {
        if (active != 0) return false
        selection.value = BrowserSelection(BrowserBackend.DISABLED)
        return true
    }

    suspend fun choose(target: BrowserBackend, busy: () -> Boolean): String {
        require(target != BrowserBackend.DISABLED)
        if (!operations.tryLock()) return WAIT
        val previous = current.value.backend
        try {
            if (target == previous) return "Already selected."
            if (busy()) return BUSY
            if (target == BrowserBackend.COMPANION) {
                val result = probe()
                if (!result.selectable) return result.message
            }
            if (busy() || !pause()) return BUSY
            var next = previous
            try {
                if (target == BrowserBackend.COMPANION && !closeSessions()) return BUSY
                if (busy()) return BUSY
                return withContext(NonCancellable) {
                    if (save(target)) {
                        next = target
                        if (next == BrowserBackend.BUILT_IN) "Built-in browser selected."
                        else "Rivet Browser selected. Agent tools drive it."
                    } else {
                        next = BrowserBackend.DISABLED
                        "Couldn’t save this choice. Browsing is off. Choose an engine again."
                    }
                }
            } finally {
                selection.value = BrowserSelection(next)
            }
        } finally { operations.unlock() }
    }

    suspend fun checkStatus(): String {
        if (!operations.tryLock()) return WAIT
        return try { probe().message } finally { operations.unlock() }
    }

    suspend fun open(launch: () -> Boolean): String? {
        if (!operations.tryLock()) return WAIT
        return try {
            if (current.value.backend != BrowserBackend.COMPANION) return "Choose a browser in Settings."
            val result = probe()
            if (!result.selectable) result.message
            else if (!launch()) "Couldn’t open Rivet Browser. Check the app in Settings."
            else null
        } finally { operations.unlock() }
    }

    companion object {
        private const val BUSY = "Finish or stop the current task before switching browsers."
        private const val WAIT = "A browser check is in progress."

        fun forApp(app: Context, client: CompanionBrowserClient, close: suspend () -> Boolean): BrowserBackendRouter {
            val prefs = app.getSharedPreferences("browser_backend", Context.MODE_PRIVATE)
            val initial = try {
                when (prefs.getString("choice", null)) {
                    null, "built_in" -> BrowserBackend.BUILT_IN
                    "companion" -> BrowserBackend.COMPANION
                    else -> BrowserBackend.DISABLED
                }
            } catch (_: ClassCastException) { BrowserBackend.DISABLED }
            return BrowserBackendRouter(initial, save = { backend ->
                withContext(Dispatchers.IO) {
                    val choice = if (backend == BrowserBackend.BUILT_IN) "built_in" else "companion"
                    try { prefs.edit().putString("choice", choice).commit() }
                    catch (_: RuntimeException) { false }
                }
            }, probe = client::status, closeSessions = close)
        }
    }
}

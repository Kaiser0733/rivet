package com.kaiser.rivet.browser.companion.engine

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/** Native half of the built-in page bridge. Replies never log or persist script results. */
internal class GeckoAgentBridge(private val main: Handler = Handler(Looper.getMainLooper())) {
    private class Pending(val result: (EvalOutcome) -> Unit, val timeout: Runnable)
    private class Waiter(val run: () -> Unit, val timeout: Runnable, var done: Boolean = false)

    private var port: WebExtension.Port? = null
    private var extension: WebExtension? = null
    private var installing = false
    private var nextId = 1
    private val pending = mutableMapOf<Int, Pending>()
    private val waiters = mutableListOf<Waiter>()
    var failed = false
        private set
    var failedReason: String? = null
        private set
    private var closed = false

    fun install(runtime: GeckoRuntime) {
        if (closed || installing) return
        installing = true
        failed = false
        failedReason = null
        runtime.webExtensionController.ensureBuiltIn(EXTENSION_URI, EXTENSION_ID).accept({ ext ->
            installing = false
            if (closed) return@accept
            if (ext == null) {
                markFailed("The Rivet Browser script bridge extension failed to load.")
            } else {
                extension = ext
                ext.setMessageDelegate(messageDelegate, NATIVE_APP)
            }
        }, {
            installing = false
            if (!closed) markFailed("The Rivet Browser script bridge extension failed to install.")
        })
    }

    fun reconnectIfNeeded(runtime: GeckoRuntime) {
        if (closed || port != null || installing) return
        val existing = extension
        if (existing != null) {
            runCatching { existing.setMessageDelegate(messageDelegate, NATIVE_APP) }
        } else {
            install(runtime)
        }
    }

    private fun markFailed(reason: String) {
        failed = true
        failedReason = reason
        val waiting = waiters.toList()
        waiters.clear()
        for (waiter in waiting) {
            if (!waiter.done) {
                waiter.done = true
                main.removeCallbacks(waiter.timeout)
                waiter.run()
            }
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(newPort: WebExtension.Port) {
            if (closed || newPort.name != NATIVE_APP) {
                runCatching { newPort.disconnect() }
                return
            }
            if (port != null && port !== newPort) runCatching { port?.disconnect() }
            port = newPort
            failed = false
            failedReason = null
            newPort.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, sender: WebExtension.Port) {
                    if (port === sender) handleReply(message)
                }

                override fun onDisconnect(sender: WebExtension.Port) {
                    if (port !== sender) return
                    port = null
                    failPending("The Rivet Browser script bridge disconnected.")
                }
            })
            val ready = waiters.toList()
            waiters.clear()
            for (waiter in ready) {
                if (!waiter.done) {
                    waiter.done = true
                    main.removeCallbacks(waiter.timeout)
                    waiter.run()
                }
            }
        }
    }

    fun eval(script: String, mainWorld: Boolean, completed: (String?) -> Unit) {
        evalOutcome(script, mainWorld, EVAL_TIMEOUT_MS) { outcome ->
            completed((outcome as? EvalOutcome.Value)?.text)
        }
    }

    fun evalOutcome(
        script: String,
        mainWorld: Boolean,
        timeoutMs: Long = EVAL_TIMEOUT_MS,
        completed: (EvalOutcome) -> Unit,
    ) {
        if (closed) {
            completed(EvalOutcome.Failed("renderer_unresponsive", "Rivet Browser closed the script bridge."))
            return
        }
        val current = port
        if (current == null) {
            if (failed && !installing) {
                completed(EvalOutcome.Failed("renderer_unresponsive",
                    failedReason ?: "The Rivet Browser script bridge is unavailable."))
                return
            }
            val waitMs = timeoutMs.coerceAtMost(CONNECT_WAIT_MS)
            lateinit var waiter: Waiter
            val timeout = Runnable {
                if (waiter.done) return@Runnable
                waiter.done = true
                waiters.remove(waiter)
                if (port != null) evalOutcome(script, mainWorld, timeoutMs, completed)
                else completed(EvalOutcome.Failed("renderer_unresponsive",
                    failedReason ?: "The Rivet Browser script bridge did not connect."))
            }
            waiter = Waiter(
                run = {
                    if (port != null) evalOutcome(script, mainWorld, timeoutMs, completed)
                    else completed(EvalOutcome.Failed("renderer_unresponsive",
                        failedReason ?: "The Rivet Browser script bridge is unavailable."))
                },
                timeout = timeout,
            )
            waiters.add(waiter)
            main.postDelayed(timeout, waitMs)
            return
        }
        val id = nextId++
        val timeout = Runnable {
            val entry = pending.remove(id) ?: return@Runnable
            entry.result(EvalOutcome.Failed("page_slow",
                "The page did not respond to script evaluation in time."))
        }
        pending[id] = Pending(completed, timeout)
        main.postDelayed(timeout, timeoutMs)
        runCatching {
            current.postMessage(JSONObject().put("id", id).put("script", script).put("mainWorld", mainWorld))
        }.onFailure {
            pending.remove(id)?.let {
                main.removeCallbacks(it.timeout)
                it.result(EvalOutcome.Failed("renderer_unresponsive",
                    "The Rivet Browser script bridge stopped accepting messages."))
            }
        }
    }

    private fun handleReply(message: Any?) {
        val json = message as? JSONObject ?: return
        val id = json.optInt("id", -1)
        val entry = pending.remove(id) ?: return
        main.removeCallbacks(entry.timeout)
        if (!json.optBoolean("ok", false)) {
            val kind = json.optString("error")
            if (kind == "no_active_tab") {
                entry.result(EvalOutcome.Failed("renderer_unresponsive",
                    "Rivet Browser lost its active tab link to the script bridge."))
            } else {
                entry.result(EvalOutcome.Failed("browser_eval_failed",
                    "The page script threw an error or could not run in Rivet Browser."))
            }
            return
        }
        val value = json.opt("value")
        entry.result(EvalOutcome.Value(when (value) {
            null, JSONObject.NULL -> null
            is String -> value
            else -> value.toString()
        }))
    }

    fun failPending(reason: String = "The Rivet Browser script bridge disconnected.") {
        val all = pending.values.toList()
        pending.clear()
        for (entry in all) {
            main.removeCallbacks(entry.timeout)
            entry.result(EvalOutcome.Failed("renderer_unresponsive", reason))
        }
    }

    fun shutdown() {
        closed = true
        failed = true
        failedReason = "Rivet Browser closed the script bridge."
        failPending(failedReason!!)
        val waiting = waiters.toList()
        waiters.clear()
        for (waiter in waiting) {
            if (!waiter.done) {
                waiter.done = true
                main.removeCallbacks(waiter.timeout)
                waiter.run()
            }
        }
        runCatching { port?.disconnect() }
        port = null
        extension = null
    }

    private companion object {
        const val NATIVE_APP = "rivetBrowserAgent"
        const val EXTENSION_URI = "resource://android/assets/extensions/rivet_agent/"
        const val EXTENSION_ID = "rivet-agent@kaiser.rivet"
        const val EVAL_TIMEOUT_MS = 12_000L
        const val CONNECT_WAIT_MS = 4_000L
    }
}

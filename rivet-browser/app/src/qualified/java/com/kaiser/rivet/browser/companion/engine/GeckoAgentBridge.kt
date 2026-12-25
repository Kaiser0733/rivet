package com.kaiser.rivet.browser.companion.engine

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/** Native half of the built-in page bridge. Replies never log or persist script results. */
internal class GeckoAgentBridge(private val main: Handler = Handler(Looper.getMainLooper())) {
    private class Pending(val result: (String?) -> Unit, val timeout: Runnable)
    private class Waiter(val expiresAtMs: Long, val run: () -> Unit, var done: Boolean = false)

    private var port: WebExtension.Port? = null
    private var nextId = 1
    private val pending = mutableMapOf<Int, Pending>()
    private val waiters = mutableListOf<Waiter>()
    var failed = false
        private set

    fun install(runtime: GeckoRuntime) {
        runtime.webExtensionController.ensureBuiltIn(EXTENSION_URI, EXTENSION_ID).accept({ extension ->
            if (extension == null) failed = true else extension.setMessageDelegate(messageDelegate, NATIVE_APP)
        }, { failed = true })
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(newPort: WebExtension.Port) {
            if (newPort.name != NATIVE_APP) return
            if (port != null && port !== newPort) runCatching { port?.disconnect() }
            port = newPort
            newPort.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, sender: WebExtension.Port) {
                    if (port === sender) handleReply(message)
                }

                override fun onDisconnect(sender: WebExtension.Port) {
                    if (port !== sender) return
                    port = null
                    failPending()
                }
            })
            retryWaitersCleanup()
        }
    }

    fun eval(script: String, mainWorld: Boolean, completed: (String?) -> Unit) {
        val current = port
        if (current == null) {
            val item = Waiter(System.currentTimeMillis() + CONNECT_WAIT_MS, {})
            fun tick() {
                if (item.done) return
                if (port != null || System.currentTimeMillis() >= item.expiresAtMs) {
                    item.done = true
                    waiters.remove(item)
                    if (port != null) eval(script, mainWorld, completed) else completed(null)
                } else {
                    main.postDelayed(Runnable { tick() }, 200L)
                }
            }
            waiters.add(item)
            main.postDelayed(Runnable { tick() }, 200L)
            return
        }
        val id = nextId++
        val timeout = Runnable {
            val entry = pending.remove(id) ?: return@Runnable
            entry.result(null)
        }
        pending[id] = Pending(completed, timeout)
        main.postDelayed(timeout, EVAL_TIMEOUT_MS)
        runCatching {
            current.postMessage(JSONObject().put("id", id).put("script", script).put("mainWorld", mainWorld))
        }.onFailure {
            pending.remove(id)?.let { main.removeCallbacks(it.timeout); it.result(null) }
        }
    }

    private fun retryWaitersCleanup() {
        val now = System.currentTimeMillis()
        val expired = waiters.filter { it.expiresAtMs < now }
        expired.forEach { it.done = true }
        waiters.removeAll { it.done }
    }

    private fun handleReply(message: Any?) {
        val json = message as? JSONObject ?: return
        val id = json.optInt("id", -1)
        val entry = pending.remove(id) ?: return
        main.removeCallbacks(entry.timeout)
        if (!json.optBoolean("ok", false)) {
            entry.result(null)
            return
        }
        val value = json.opt("value")
        entry.result(when (value) {
            null, JSONObject.NULL -> null
            is String -> value
            else -> value.toString()
        })
    }

    fun failPending() {
        val all = pending.values.toList()
        pending.clear()
        for (entry in all) {
            main.removeCallbacks(entry.timeout)
            entry.result(null)
        }
    }

    fun shutdown() {
        failed = true
        failPending()
        waiters.forEach { it.done = true }
        waiters.clear()
        runCatching { port?.disconnect() }
        port = null
    }

    private companion object {
        const val NATIVE_APP = "rivetBrowserAgent"
        const val EXTENSION_URI = "resource://android/assets/extensions/rivet_agent/"
        const val EXTENSION_ID = "rivet-agent@kaiser.rivet"
        const val EVAL_TIMEOUT_MS = 15_000L
        const val CONNECT_WAIT_MS = 6_000L
    }
}

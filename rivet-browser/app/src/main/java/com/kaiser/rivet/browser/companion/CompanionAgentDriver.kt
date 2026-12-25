package com.kaiser.rivet.browser.companion

import android.os.Handler
import android.os.Looper
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.control.BrowserLease
import com.kaiser.rivet.browser.companion.control.BrowserPage
import com.kaiser.rivet.browser.companion.control.BrowserTask
import com.kaiser.rivet.browser.companion.control.PageClass
import com.kaiser.rivet.browser.companion.engine.AgentBrowserPort
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.ipc.BrowserDomScripts
import org.json.JSONObject
import java.util.UUID

internal class DriverReply(val ok: Boolean, val code: String = "", val body: String = "{}") {
    val userDriving get() = !ok && code == "browser_user_driving"
}

/**
 * Serial agent queue on the main thread. Take control and Stop work live outside the queue in
 * BrowserControl, so a slow page never delays them; late replies re-check the lease before export.
 */
internal class CompanionAgentDriver(
    private val channel: UUID,
    private val control: BrowserControl,
    private val browser: ManualBrowser,
    private val hooks: AgentBrowserPort?,
    private val main: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    private class Queued(val op: String, val args: JSONObject, val reply: (DriverReply) -> Unit)

    private sealed interface Gate {
        class Ready(val lease: BrowserLease) : Gate
        object UserDriving : Gate
        object PrivatePage : Gate
        class Fail(val code: String, val message: String) : Gate
    }

    private val queue = ArrayDeque<Queued>()
    private var active = false
    private var activeCancel: (() -> Unit)? = null
    private var closed = false
    var onStateChange: (() -> Unit)? = null
    private val browserObserver: () -> Unit = { onStateChange?.invoke() }

    init {
        browser.addObserver(browserObserver)
    }

    fun submit(op: String, argsJson: String?, reply: (DriverReply) -> Unit) {
        val args = runCatching { JSONObject(argsJson ?: "{}") }.getOrNull()
        if (args == null) {
            reply(error("invalid_arguments", "Command arguments must be a JSON object."))
            return
        }
        main.post {
            if (closed) {
                reply(error("browser_companion_offline", "Rivet Browser closed this connection."))
                return@post
            }
            when (op) {
                "status" -> reply(DriverReply(true, body = statusJson().toString()))
                "cancel" -> cancelActive()
                else -> {
                    if (queue.size >= MAX_QUEUED) {
                        reply(error("browser_busy", "Too many browser actions are queued in Rivet Browser."))
                    } else {
                        queue.addLast(Queued(op, args, reply))
                        pump()
                    }
                }
            }
        }
    }

    private fun pump() {
        if (closed || active) return
        val next = queue.removeFirstOrNull() ?: return
        active = true
        var settled = false
        val finish: (DriverReply) -> Unit = { result ->
            if (!settled) {
                settled = true
                activeCancel = null
                active = false
                next.reply(result)
                pump()
            }
        }
        runCatching { run(next.op, next.args, finish) }.onFailure {
            finish(error("browser_error", "The browser action could not finish in Rivet Browser."))
        }
    }

    private fun run(op: String, args: JSONObject, finish: (DriverReply) -> Unit) {
        when (op) {
            "open" -> withGate(finish) { lease -> runOpen(args, lease, finish) }
            "script" -> withGate(finish) { lease -> runScript(args, lease, finish) }
            "back" -> withGate(finish) { lease -> runBack(lease, finish) }
            "key" -> withGate(finish) { lease -> runKey(args, lease, finish) }
            "swipe" -> withGate(finish) { lease -> runSwipe(args, lease, finish) }
            "shot" -> withGate(finish) { lease -> runShot(args, lease, finish) }
            "reset" -> withGate(finish) { lease -> runReset(args, lease, finish) }
            "close" -> withGate(finish) {
                browser.agentEndTask()
                finish(DriverReply(true, body = JSONObject().put("closed", true).toString()))
            }
            else -> finish(error("invalid_arguments", "Unknown Rivet Browser command."))
        }
    }

    private fun cancelActive() {
        val cancelled = queue.toList()
        queue.clear()
        for (item in cancelled) item.reply(error("browser_stopped", "Rivet stopped this task in Rivet Browser."))
        val cancel = activeCancel
        activeCancel = null
        cancel?.invoke()
        browser.agentEndTask()
    }

    private fun withGate(finish: (DriverReply) -> Unit, action: (BrowserLease) -> Unit) {
        gate(0) { result ->
            when (result) {
                is Gate.Ready -> action(result.lease)
                Gate.UserDriving -> finish(userDriving(
                    "You have control of Rivet Browser. Tap Hand browser to Rivet to return control."))
                Gate.PrivatePage -> finish(error("browser_private_tab",
                    "This page in Rivet Browser is private. Only you can view or control it."))
                is Gate.Fail -> finish(error(result.code, result.message))
            }
        }
    }

    private fun gate(attempt: Int, reply: (Gate) -> Unit) {
        if (closed) {
            reply(Gate.Fail("browser_companion_offline", "Rivet Browser closed this connection."))
            return
        }
        if (hooks == null) {
            reply(Gate.Fail("browser_companion_unavailable", "Rivet Browser engine is not available for agent tools."))
            return
        }
        val owner = browser.chrome.owner
        when {
            control.attachedChannel() != channel && control.attachedChannel() != null ->
                reply(Gate.Fail("browser_backend_changed", "Another Rivet connection owns Rivet Browser."))
            owner == BrowserControl.Owner.AGENT -> {
                val current = control.currentLease()
                if (current != null) reply(Gate.Ready(current)) else retryGate(attempt, reply)
            }
            owner == BrowserControl.Owner.USER && browser.chrome.paused -> reply(Gate.UserDriving)
            owner == BrowserControl.Owner.USER && browser.notice == ManualBrowser.Notice.PRIVATE ->
                reply(Gate.PrivatePage)
            owner == BrowserControl.Owner.USER -> {
                val page = control.currentPage()
                    ?: BrowserPage(browser.slot, UUID.randomUUID(), 1L, browser.slot, PageClass.PUBLIC)
                val granted = control.startAgent(channel, newTask(), page)
                if (granted != null) reply(Gate.Ready(granted)) else retryGate(attempt, reply)
            }
            owner == BrowserControl.Owner.OFF -> reply(Gate.Fail("browser_companion_off", "Rivet Browser is off."))
            else -> retryGate(attempt, reply)
        }
    }

    private fun newTask() = BrowserTask(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())

    private fun retryGate(attempt: Int, reply: (Gate) -> Unit) {
        if (attempt >= 25) {
            reply(Gate.Fail("browser_busy", "Rivet Browser is still switching control."))
            return
        }
        main.postDelayed({ gate(attempt + 1, reply) }, 60L)
    }

    private fun runOpen(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val url = args.optString("url").trim()
        if (url.isEmpty()) {
            finish(error("browser_invalid_url", "browser_open needs an HTTPS URL or search words."))
            return
        }
        val timeout = args.optLong("timeout_ms", 25_000L).coerceIn(3_000L, 60_000L)
        if (!browser.agentGo(url, args.optBoolean("new_tab", false))) {
            val code = when (browser.notice) {
                ManualBrowser.Notice.INVALID -> "browser_invalid_url"
                ManualBrowser.Notice.FULL -> "browser_tabs_full"
                else -> "browser_load_failed"
            }
            finish(error(code, when (code) {
                "browser_invalid_url" -> "Only secure HTTPS addresses can open in Rivet Browser."
                "browser_tabs_full" -> "Two tabs are open in Rivet Browser. Close one or reuse this tab."
                else -> "Rivet Browser couldn't start loading that page."
            }))
            return
        }
        awaitLoad(lease, timeout) { reason ->
            if (reason == "browser_stopped") {
                finish(error(reason, "Rivet stopped this task before the page finished loading."))
            } else if (reason != null) {
                finish(error(reason, "Page load timed out in Rivet Browser. Check browser_status before retrying.",
                    includeStatus = true))
            } else {
                deliverDom(lease, finish) { extra -> finish(DriverReply(true, body = extra)) }
            }
        }
    }

    private fun deliverDom(lease: BrowserLease, finish: (DriverReply) -> Unit, send: (String) -> Unit) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.evalJs(BrowserDomScripts.readDom(), false) { raw ->
            if (!stillOwned(lease, finish)) return@evalJs
            if (raw == null) {
                finish(DriverReply(true, body = statusJson().toString()))
            } else {
                val dom = runCatching { JSONObject(raw) }.getOrNull()
                send(statusJson().apply { if (dom != null) put("dom", dom) }.toString())
            }
        }
    }

    // reason is null when the load settles, "browser_timeout" on timeout, or "browser_stopped" on cancel.
    private fun awaitLoad(lease: BrowserLease, timeoutMs: Long, done: (String?) -> Unit) {
        var finished = false
        lateinit var callback: () -> Unit
        lateinit var complete: (String?) -> Unit
        val timeoutRunnable = Runnable { complete("browser_timeout") }
        complete = { reason ->
            if (!finished) {
                finished = true
                main.removeCallbacks(timeoutRunnable)
                browser.removeObserver(callback)
                activeCancel = null
                if (reason == "browser_timeout") browser.agentCancelLoad()
                done(reason)
            }
        }
        callback = {
            if (!browser.loading || !control.ownsLease(lease)) {
                complete(if (control.ownsLease(lease)) null else "browser_stopped")
            }
        }
        activeCancel = { complete("browser_stopped") }
        browser.addObserver(callback)
        main.postDelayed(timeoutRunnable, timeoutMs)
        callback()
    }

    private fun runScript(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val script = args.optString("script")
        if (script.isBlank() || script.length > 32_000) {
            finish(error("invalid_arguments", "script must be non-empty and within 32000 characters."))
            return
        }
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.evalJs(script, args.optBoolean("main_world", false)) { raw ->
            if (!stillOwned(lease, finish)) return@evalJs
            if (raw == null) finish(error("browser_eval_failed", "The page script didn't finish in Rivet Browser."))
            else finish(DriverReply(true, body = JSONObject().put("result", raw).toString()))
        }
    }

    private fun runBack(lease: BrowserLease, finish: (DriverReply) -> Unit) {
        if (!browser.agentHistory(History.BACK)) {
            finish(DriverReply(true, body = statusJson().put("went_back", false).toString()))
            return
        }
        awaitLoad(lease, 15_000L) {
            finish(DriverReply(true, body = statusJson().put("went_back", true).toString()))
        }
    }

    private fun runKey(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val keyCode = args.optInt("key_code", 0)
        if (keyCode <= 0) {
            finish(error("invalid_arguments", "browser_key needs a valid key code."))
            return
        }
        val selector = args.optString("selector").takeIf { it.isNotBlank() }
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        val dispatch: () -> Unit = {
            runner.keyEvent(keyCode, args.optInt("meta_state", 0), args.optString("action", "press"),
                args.optInt("hold_ms", 50).coerceIn(0, 2_000)) { ok ->
                if (!stillOwned(lease, finish)) return@keyEvent
                if (!ok) finish(error("browser_key_failed", "Rivet Browser couldn't send that key."))
                else finish(DriverReply(true, body = JSONObject()
                    .put("dispatched", true).put("url", safeUrl()).toString()))
            }
        }
        if (selector == null) {
            dispatch()
        } else {
            runner.evalJs(BrowserDomScripts.focus(selector), false) { raw ->
                if (!stillOwned(lease, finish)) return@evalJs
                val parsed = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
                when {
                    parsed?.optBoolean("sensitive") == true -> finish(error("browser_sensitive_field",
                        "Rivet won't send keys to a password, code, or payment field. Type it yourself."))
                    parsed?.optBoolean("focused") != true -> finish(error("browser_target",
                        "Rivet couldn't find that field in Rivet Browser. Read the page again."))
                    else -> dispatch()
                }
            }
        }
    }

    private fun runSwipe(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.swipe(args.optInt("x1", 500), args.optInt("y1", 800),
            args.optInt("x2", 500), args.optInt("y2", 200)) { ok ->
            if (!stillOwned(lease, finish)) return@swipe
            if (!ok) finish(error("browser_swipe_failed", "Rivet Browser couldn't complete that swipe."))
            else finish(DriverReply(true, body = JSONObject().put("swiped", true).put("url", safeUrl()).toString()))
        }
    }

    private fun runShot(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        if (browser.notice == ManualBrowser.Notice.PRIVATE) {
            finish(error("browser_private_tab", "Screenshots are blocked on private pages in Rivet Browser."))
            return
        }
        runner.screenshot(args.optInt("max_width", 960).coerceIn(320, 1280)) { shot ->
            if (!stillOwned(lease, finish)) return@screenshot
            if (shot == null) {
                finish(error("browser_shot_failed", "Rivet Browser couldn't capture the viewport."))
                return@screenshot
            }
            finish(DriverReply(true, body = JSONObject()
                .put("width", shot.width).put("height", shot.height)
                .put("mime", "image/webp").put("data", shot.base64Webp).toString()))
        }
    }

    private fun runReset(args: JSONObject, lease: BrowserLease, finish: (DriverReply) -> Unit) {
        val reopen = if (args.has("reopen")) args.optBoolean("reopen") else true
        val clear = args.optBoolean("clear_storage", false)
        val afterClear: () -> Unit = {
            if (reopen && browser.live != null && browser.agentHistory(History.RELOAD)) {
                awaitLoad(lease, 20_000L) { finish(DriverReply(true, body = statusJson().toString())) }
            } else {
                finish(DriverReply(true, body = statusJson().toString()))
            }
        }
        if (clear) {
            hooks?.clearSiteData { ok ->
                if (!ok) finish(error("browser_reset_failed", "Rivet Browser couldn't clear site data.")) else afterClear()
            } ?: finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        } else afterClear()
    }

    private fun stillOwned(lease: BrowserLease, finish: (DriverReply) -> Unit): Boolean {
        if (closed) return false
        if (control.ownsLease(lease)) return true
        finish(if (browser.chrome.paused) {
            userDriving("You have control of Rivet Browser. The last action was stopped and not replayed.")
        } else {
            error("browser_stopped", "Rivet stopped this task in Rivet Browser before the action finished.")
        })
        return false
    }

    private fun safeUrl(): String =
        if (browser.notice == ManualBrowser.Notice.PRIVATE) "" else browser.address.orEmpty()

    private fun statusJson(): JSONObject {
        val size = hooks?.viewportSize() ?: (0 to 0)
        val state = control.state()
        return JSONObject()
            .put("alive", hooks != null && browser.chrome.owner != BrowserControl.Owner.OFF)
            .put("healthy", hooks != null && state != com.kaiser.rivet.browser.ipc.BrowserWire.State.PRIVATE)
            .put("mode", "companion")
            .put("backend", "companion")
            .put("url", safeUrl())
            .put("title", browser.title.orEmpty())
            .put("tier", "normal")
            .put("user_driving", browser.chrome.owner != BrowserControl.Owner.AGENT)
            .put("agent_driving", browser.chrome.owner == BrowserControl.Owner.AGENT)
            .put("owner", browser.chrome.owner.name.lowercase())
            .put("paused", browser.chrome.paused)
            .put("can_resume", browser.chrome.canResume)
            .put("private_page", browser.notice == ManualBrowser.Notice.PRIVATE)
            .put("loading", browser.loading)
            .put("tab_count", browser.count)
            .put("selected_tab", browser.selected)
            .put("notice", browser.notice.name.lowercase())
            .put("viewport", JSONObject().put("width", size.first).put("height", size.second))
    }

    private fun error(code: String, message: String, includeStatus: Boolean = false): DriverReply {
        val body = JSONObject().put("detail", message)
        if (includeStatus) body.put("url", safeUrl()).put("title", browser.title.orEmpty())
        return DriverReply(false, code, body.toString())
    }

    private fun userDriving(message: String) = DriverReply(false, "browser_user_driving",
        JSONObject().put("detail", message).toString())

    override fun close() {
        closed = true
        onStateChange = null
        browser.removeObserver(browserObserver)
        main.post { queue.clear(); activeCancel = null }
    }

    private companion object {
        const val MAX_QUEUED = 16
    }
}

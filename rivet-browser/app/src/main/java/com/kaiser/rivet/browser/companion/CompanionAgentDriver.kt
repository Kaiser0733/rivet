package com.kaiser.rivet.browser.companion

import android.os.Handler
import android.os.Looper
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.AgentBrowserPort
import com.kaiser.rivet.browser.companion.engine.EvalOutcome
import com.kaiser.rivet.browser.companion.engine.Navigation.History
import com.kaiser.rivet.browser.ipc.BrowserDomScripts
import org.json.JSONObject
import java.util.UUID

internal class DriverReply(val ok: Boolean, val code: String = "", val body: String = "{}")

/** Serial agent queue on the main thread. User input never takes a lock on the page. */
internal class CompanionAgentDriver(
    private val channel: UUID,
    private val control: BrowserControl,
    private val browser: ManualBrowser,
    private val hooks: AgentBrowserPort?,
    private val main: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    private class Queued(val op: String, val args: JSONObject, val reply: (DriverReply) -> Unit)

    private sealed interface Gate {
        object Ready : Gate
        object PrivatePage : Gate
        class Fail(val code: String, val message: String) : Gate
    }

    private val queue = ArrayDeque<Queued>()
    private var active = false
    private var activeCancel: (() -> Unit)? = null
    private var activeFinish: ((DriverReply) -> Unit)? = null
    private var recovering = false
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
                "status" -> replyStatus(reply)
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
        browser.agentWorking(true)
        var settled = false
        val finish: (DriverReply) -> Unit = { result ->
            if (!settled) {
                settled = true
                activeCancel = null
                activeFinish = null
                active = false
                if (queue.isEmpty()) browser.agentWorking(false)
                next.reply(result)
                pump()
            }
        }
        activeFinish = finish
        runCatching { run(next.op, next.args, finish) }.onFailure {
            finish(error("browser_error", "The browser action could not finish in Rivet Browser."))
        }
    }

    private fun run(op: String, args: JSONObject, finish: (DriverReply) -> Unit) {
        when (op) {
            "open" -> withGate(finish) { runOpen(args, finish) }
            "script" -> withGate(finish) { runScript(args, finish) }
            "back" -> withGate(finish) { runBack(finish) }
            "key" -> withGate(finish) { runKey(args, finish) }
            "swipe" -> withGate(finish) { runSwipe(args, finish) }
            "shot" -> withGate(finish) { runShot(args, finish) }
            "reset" -> withGate(finish) { runReset(args, finish) }
            "close" -> withGate(finish) {
                finish(DriverReply(true, body = JSONObject().put("closed", true).toString()))
            }
            else -> finish(error("invalid_arguments", "Unknown Rivet Browser command."))
        }
    }

    private fun cancelActive() {
        val hadWork = active || activeCancel != null || activeFinish != null
        val cancelled = queue.toList()
        queue.clear()
        for (item in cancelled) item.reply(error("browser_stopped", "Rivet stopped this task in Rivet Browser."))
        val cancel = activeCancel
        activeCancel = null
        cancel?.invoke()
        activeFinish?.invoke(error("browser_stopped", "Rivet stopped this task in Rivet Browser."))
        if (hadWork) browser.agentCancelLoad()
    }

    private fun withGate(finish: (DriverReply) -> Unit, action: () -> Unit) {
        when (val result = gate()) {
            Gate.Ready -> action()
            Gate.PrivatePage -> finish(error("browser_private_tab",
                "This page in Rivet Browser is private. Only you can view it."))
            is Gate.Fail -> finish(error(result.code, result.message))
        }
    }

    private fun gate(): Gate {
        if (closed) return Gate.Fail("browser_companion_offline", "Rivet Browser closed this connection.")
        if (hooks == null) {
            return Gate.Fail("browser_companion_unavailable", "Rivet Browser engine is not available for agent tools.")
        }
        val attached = control.attachedChannel()
        if (attached != null && attached != channel) {
            return Gate.Fail("browser_backend_changed", "Another Rivet connection owns Rivet Browser.")
        }
        if (browser.personalOnly) {
            return Gate.Fail("browser_companion_unavailable", "Rivet Browser agent access is off.")
        }
        if (browser.notice == ManualBrowser.Notice.PRIVATE) return Gate.PrivatePage
        return Gate.Ready
    }

    private fun runOpen(args: JSONObject, finish: (DriverReply) -> Unit) {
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
        awaitLoad(timeout) { reason ->
            if (reason == "browser_stopped") {
                finish(error(reason, "Rivet stopped this task before the page finished loading."))
            } else if (reason != null) {
                finish(error(reason, "Page load timed out in Rivet Browser. Check browser_status before retrying.",
                    includeStatus = true))
            } else {
                deliverDom(finish) { extra -> finish(DriverReply(true, body = extra)) }
            }
        }
    }

    private fun replyStatus(reply: (DriverReply) -> Unit) {
        val runner = hooks
        if (runner == null || browser.live == null || browser.notice == ManualBrowser.Notice.PRIVATE) {
            val detail = when {
                runner == null -> "Rivet Browser engine is not available."
                browser.notice == ManualBrowser.Notice.PRIVATE -> "This page is private."
                else -> null
            }
            val healthy = runner != null && browser.notice != ManualBrowser.Notice.PRIVATE
            reply(DriverReply(true, body = statusJson(healthy, detail).toString()))
            return
        }
        var done = false
        val timeout = Runnable {
            if (done || closed) return@Runnable
            done = true
            reply(DriverReply(true, body = statusJson(false, "The script bridge probe timed out.").toString()))
        }
        main.postDelayed(timeout, STATUS_PROBE_TIMEOUT_MS)
        runner.probeBridge { ok, reason ->
            if (done || closed) return@probeBridge
            if (!ok) {
                done = true
                main.removeCallbacks(timeout)
                reply(DriverReply(true, body = statusJson(false,
                    reason ?: "The script bridge did not answer.").toString()))
                return@probeBridge
            }
            runner.evalJsOutcome(BrowserDomScripts.probe, false) { outcome ->
                if (done || closed) return@evalJsOutcome
                done = true
                main.removeCallbacks(timeout)
                val body = statusJson(true, null)
                val raw = (outcome as? EvalOutcome.Value)?.text
                if (!raw.isNullOrBlank()) {
                    runCatching { JSONObject(raw) }.getOrNull()?.let { body.put("page_probe", it) }
                }
                reply(DriverReply(true, body = body.toString()))
            }
        }
    }

    private fun attemptRecovery(alreadyRetried: Boolean, onRecovered: () -> Unit, onFailed: () -> Unit) {
        val runner = hooks
        if (closed || alreadyRetried || recovering || runner == null || browser.live == null) {
            onFailed()
            return
        }
        recovering = true
        var cancelled = false
        activeCancel = {
            cancelled = true
            recovering = false
        }
        runner.respawnRenderer { ok ->
            if (cancelled || closed) return@respawnRenderer
            recovering = false
            activeCancel = null
            if (ok) onRecovered() else onFailed()
        }
    }

    private fun deliverDom(finish: (DriverReply) -> Unit, send: (String) -> Unit) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.evalJsOutcome(BrowserDomScripts.readDom(), false) { outcome ->
            if (closed) return@evalJsOutcome
            when (outcome) {
                is EvalOutcome.Value -> {
                    val raw = outcome.text
                    if (raw == null) {
                        finish(DriverReply(true, body = statusJson(true, null).toString()))
                    } else {
                        val dom = runCatching { JSONObject(raw) }.getOrNull()
                        send(statusJson(true, null).apply { if (dom != null) put("dom", dom) }.toString())
                    }
                }
                is EvalOutcome.Failed -> {
                    val status = statusJson(false, outcome.detail)
                        .put("dom_error", outcome.code)
                        .put("dom_error_detail", outcome.detail)
                    finish(DriverReply(true, body = status.toString()))
                }
            }
        }
    }

    // reason is null when the load settles, "browser_timeout" on timeout, or "browser_stopped" on cancel.
    private fun awaitLoad(timeoutMs: Long, done: (String?) -> Unit) {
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
            if (!browser.loading) complete(null)
        }
        activeCancel = { complete("browser_stopped") }
        browser.addObserver(callback)
        main.postDelayed(timeoutRunnable, timeoutMs)
        callback()
    }

    private fun runScript(args: JSONObject, finish: (DriverReply) -> Unit, retried: Boolean = false) {
        val script = args.optString("script")
        if (script.isBlank() || script.length > 32_000) {
            finish(error("invalid_arguments", "script must be non-empty and within 32000 characters."))
            return
        }
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.evalJsOutcome(script, args.optBoolean("main_world", false)) { outcome ->
            if (closed) return@evalJsOutcome
            when (outcome) {
                is EvalOutcome.Value -> {
                    val body = JSONObject().put("result", outcome.text ?: JSONObject.NULL)
                    finish(DriverReply(true, body = body.toString()))
                }
                is EvalOutcome.Failed -> when (outcome.code) {
                    "renderer_unresponsive" -> attemptRecovery(
                        alreadyRetried = retried,
                        onRecovered = { runScript(args, finish, retried = true) },
                        onFailed = {
                            finish(error("renderer_unresponsive",
                                "Rivet Browser's script bridge is unresponsive after one automatic recovery. ${outcome.detail}"))
                        },
                    )
                    "page_slow" -> finish(error("page_slow", outcome.detail))
                    else -> finish(error(outcome.code, outcome.detail))
                }
            }
        }
    }

    private fun runBack(finish: (DriverReply) -> Unit) {
        if (!browser.agentHistory(History.BACK)) {
            finish(DriverReply(true, body = statusJson().put("went_back", false).toString()))
            return
        }
        awaitLoad(15_000L) { reason ->
            if (reason == "browser_stopped") {
                finish(error(reason, "Rivet stopped this task before the page finished loading."))
            } else {
                finish(DriverReply(true, body = statusJson().put("went_back", true).toString()))
            }
        }
    }

    private fun runKey(args: JSONObject, finish: (DriverReply) -> Unit) {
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
                if (closed) return@keyEvent
                if (!ok) finish(error("browser_key_failed", "Rivet Browser couldn't send that key."))
                else finish(DriverReply(true, body = JSONObject()
                    .put("dispatched", true).put("url", safeUrl()).toString()))
            }
        }
        if (selector == null) {
            dispatch()
        } else {
            runner.evalJs(BrowserDomScripts.focus(selector), false) { raw ->
                if (closed) return@evalJs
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

    private fun runSwipe(args: JSONObject, finish: (DriverReply) -> Unit) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        runner.swipe(args.optInt("x1", 500), args.optInt("y1", 800),
            args.optInt("x2", 500), args.optInt("y2", 200)) { ok ->
            if (closed) return@swipe
            if (!ok) finish(error("browser_swipe_failed", "Rivet Browser couldn't complete that swipe."))
            else finish(DriverReply(true, body = JSONObject().put("swiped", true).put("url", safeUrl()).toString()))
        }
    }

    private fun runShot(args: JSONObject, finish: (DriverReply) -> Unit, retried: Boolean = false) {
        val runner = hooks ?: return finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        if (browser.notice == ManualBrowser.Notice.PRIVATE) {
            finish(error("browser_private_tab", "Screenshots are blocked on private pages in Rivet Browser."))
            return
        }
        val (vw, vh) = runner.viewportSize()
        if ((vw <= 0 || vh <= 0) && !retried) {
            attemptRecovery(
                alreadyRetried = false,
                onRecovered = { runShot(args, finish, retried = true) },
                onFailed = {
                    finish(error("renderer_unresponsive",
                        "Rivet Browser viewport stayed 0×0 after one automatic recovery."))
                },
            )
            return
        }
        runner.screenshot(args.optInt("max_width", 960).coerceIn(320, 1280)) { shot ->
            if (closed) return@screenshot
            if (shot == null) {
                attemptRecovery(
                    alreadyRetried = retried,
                    onRecovered = { runShot(args, finish, retried = true) },
                    onFailed = { finish(error("browser_shot_failed", "Rivet Browser couldn't capture the viewport.")) },
                )
                return@screenshot
            }
            finish(DriverReply(true, body = JSONObject()
                .put("width", shot.width).put("height", shot.height)
                .put("mime", "image/webp").put("data", shot.base64Webp).toString()))
        }
    }

    private fun runReset(args: JSONObject, finish: (DriverReply) -> Unit) {
        val reopen = if (args.has("reopen")) args.optBoolean("reopen") else true
        val clear = args.optBoolean("clear_storage", false)
        val afterClear: () -> Unit = {
            if (reopen && browser.live != null && browser.agentHistory(History.RELOAD)) {
                awaitLoad(20_000L) { reason ->
                    if (reason == "browser_stopped") {
                        finish(error(reason, "Rivet stopped this task before the page finished loading."))
                    } else {
                        finish(DriverReply(true, body = statusJson().toString()))
                    }
                }
            } else {
                finish(DriverReply(true, body = statusJson().toString()))
            }
        }
        if (clear) {
            hooks?.clearSiteData { ok ->
                if (closed) return@clearSiteData
                if (!ok) finish(error("browser_reset_failed", "Rivet Browser couldn't clear site data.")) else afterClear()
            } ?: finish(error("browser_companion_unavailable", "Rivet Browser engine unavailable."))
        } else afterClear()
    }

    private fun safeUrl(): String =
        if (browser.notice == ManualBrowser.Notice.PRIVATE) "" else browser.address.orEmpty()

    private fun statusJson(
        healthy: Boolean = hooks != null && browser.notice != ManualBrowser.Notice.PRIVATE,
        detail: String? = null,
    ): JSONObject {
        val size = hooks?.viewportSize() ?: (0 to 0)
        return JSONObject()
            .put("alive", hooks != null && browser.sessionActive)
            .put("healthy", healthy)
            .apply { if (!detail.isNullOrBlank()) put("status_detail", detail) }
            .put("mode", "companion")
            .put("backend", "companion")
            .put("url", safeUrl())
            .put("title", browser.title.orEmpty())
            .put("tier", "normal")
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

    override fun close() {
        closed = true
        val cancel = activeCancel
        activeCancel = null
        activeFinish = null
        recovering = false
        cancel?.invoke()
        onStateChange = null
        browser.removeObserver(browserObserver)
        main.post { queue.clear() }
    }

    private companion object {
        const val MAX_QUEUED = 16
        const val STATUS_PROBE_TIMEOUT_MS = 2_500L
    }
}

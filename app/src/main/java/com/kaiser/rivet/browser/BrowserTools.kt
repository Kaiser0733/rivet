package com.kaiser.rivet.browser

import android.content.Context
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.BasicAutonomyRisk
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import com.kaiser.rivet.agent.presentablePath
import com.kaiser.rivet.workspace.SafWorkspace
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Typed browser tools. browser_eval is same-origin, synchronous, and bounded. */
class BrowserTools private constructor(
    private val session: BrowserSession,
    private val uploads: BrowserUploadTool?,
    private val runId: String?,
) {
    constructor(session: BrowserSession) : this(session, null, null)
    internal constructor(session: BrowserSession, app: Context, workspace: SafWorkspace?, inbox: File?, runId: String) :
        this(session, BrowserUploadTool(app, BrowserUploadSource(workspace, inbox), runId), runId)

    private val json = Json { ignoreUnknownKeys = true }
    private val ticket = session.backend.current.value
    private val firefox by lazy {
        FirefoxRelayRunner(session.app, BrowserRuntime.firefoxLink(session.app), session.projectKey,
            saveShot = { savePath, bytes -> saveFirefoxShot(savePath, bytes) })
    }

    suspend fun prepare(
        call: AgentToolCall,
        owner: String,
        lease: BrowserDrivingLease?,
        visionSupport: () -> VisionSupport = { VisionSupport.Unknown },
    ): PreparedAgentTool? {
        if (call.name !in NAMES) return null
        val prepared = prepare(call, visionSupport) ?: return null
        return lease?.wrap(owner, prepared) ?: prepared
    }

    suspend fun prepare(call: AgentToolCall): PreparedAgentTool? =
        prepare(call) { VisionSupport.Unknown }

    private suspend fun prepare(
        call: AgentToolCall,
        visionSupport: () -> VisionSupport,
    ): PreparedAgentTool? {
        if (call.name !in NAMES) return null
        val remote = ticket.backend == BrowserBackend.FIREFOX
        try {
            if (remote) session.backend.enterForSelectedBackend(ticket) else session.backend.enter(ticket)
        } catch (_: BrowserFailure) {
            return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { disabled(call) }
        }
        val prepared = try {
            if (remote) {
                firefox.prepare(call, visionSupport)
            } else {
                val args = runCatching { json.parseToJsonElement(call.arguments).jsonObject }
                    .getOrElse { throw BrowserFailure("invalid_arguments", "The browser tool arguments are not JSON.") }
                when (call.name) {
                    "browser_open" -> prepareOpen(call, args)
                    "browser_upload" -> uploads?.prepare(call, args, session)
                        ?: failed(call, "browser_upload_unavailable", "This browser has no file source.")
                    "browser_eval" -> readOnly(call, ActionReplay.SingleAttempt) { eval(call, args) }
                    "browser_console" -> readOnly(call) { console(call, args) }
                    "browser_key" -> prepareKey(call, args)
                    "browser_wait_for" -> readOnly(call) { waitFor(call, args) }
                    "browser_reset" -> if (args.bool("clear_storage")) {
                        PreparedAgentTool(call, AgentApprovalRequest(call, "Clear browser data?",
                            "This clears site data and cookies in the browser and may sign you out."),
                            effect = AgentToolEffect.BrowserAction) { reset(call, args) }
                    } else readOnly(call, ActionReplay.SingleAttempt) { reset(call, args) }
                    "browser_status" -> readOnly(call) { status(call) }
                    "browser_read" -> readOnly(call) { read(call, args) }
                    "browser_find" -> readOnly(call) { find(call, args) }
                    "browser_click" -> prepareClick(call, args)
                    "browser_type" -> readOnly(call, ActionReplay.SingleAttempt) { type(call, args) }
                    "browser_scroll" -> readOnly(call, ActionReplay.SingleAttempt) { scroll(call, args) }
                    "browser_back" -> readOnly(call, ActionReplay.SingleAttempt) { back(call) }
                    "browser_tap" -> prepareTap(call, args)
                    "browser_swipe" -> readOnly(call, ActionReplay.SingleAttempt) { swipe(call, args) }
                    "browser_shot" -> readOnly(call, ActionReplay.SingleAttempt) { shot(call, args, visionSupport) }
                    "browser_close" -> readOnly(call, ActionReplay.SingleAttempt) { close(call) }
                    else -> null
                }
            }
        } catch (e: BrowserFailure) {
            failed(call, e.code, e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed(call, "browser_error", "The browser action could not be prepared.")
        } finally { session.backend.leave() }
        return prepared?.withExecute {
            requireCurrentAction()
            try {
                if (remote) session.backend.enterForSelectedBackend(ticket) else session.backend.enter(ticket)
            } catch (_: BrowserFailure) { return@withExecute disabled(call) }
            try {
                if (remote) prepared.execute() else perform(call, prepared)
            } finally { session.backend.leave() }
        }
    }

    private fun disabled(call: AgentToolCall) = AgentToolResult(call.id, call.name,
        AgentToolError.content("browser_backend_changed"), error = true, summary = "Browser changed")

    private suspend fun perform(call: AgentToolCall, prepared: PreparedAgentTool): AgentToolResult {
        val task = if (call.name in cardObservers || call.name == "browser_close") null
            else session.beginBrowserTool(runId)
        var success = false
        val result = try {
            prepared.execute().also { success = !it.error }
        } catch (e: BrowserFailure) {
            failure(call, e.code, e.message)
        } catch (failure: ActionNoLongerAuthorized) {
            session.finishChatBrowserWork(runId, keepError = true)
            throw failure
        } catch (cancelled: CancellationException) {
            session.finishChatBrowserWork(runId, keepError = true)
            throw cancelled
        } catch (_: Exception) {
            failure(call, "browser_error", "The browser action could not finish.")
        } finally {
            session.finishBrowserTool(task, success)
        }
        updateCard(result)
        return result
    }

    // Deadlines and declined approvals can return from the agent loop without entering execute.
    internal fun noteTurnResults(results: List<AgentToolResult>) {
        if (ticket !== session.backend.current.value || !ticket.builtIn) return
        results.lastOrNull { it.name in NAMES && (it.error || it.name !in cardObservers) }
            ?.takeIf { it.error || it.summary == "Stopped  ${it.name}" }?.let(::updateCard)
    }

    private fun updateCard(result: AgentToolResult) {
        if (!result.error && result.name in cardObservers) return
        var retryUrl: String? = null
        var keepRetry = false
        val reason = when {
            result.error -> {
                val details = AgentToolError.details(result)
                val code = (details?.get("error") as? JsonPrimitive)?.content
                val detail = (details?.get("detail") as? JsonPrimitive)?.content ?: when (code) {
                    "denied" -> "You didn’t approve this browser action."
                    else -> (details?.get("required_action") as? JsonPrimitive)?.content
                        ?: "The browser action could not finish."
                }
                if (code == "browser_renderer_unavailable") {
                    retryUrl = (details?.get("url") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                        ?: session.state.value.chatPage?.url
                } else if (code == "already_attempted") {
                    keepRetry = true
                }
                browserNoticeCopy(code, detail).text
            }
            result.summary == "Stopped  ${result.name}" -> "The browser action stopped after repeated failures."
            else -> null
        }
        session.finishChatBrowserWork(runId, reason, retryUrl = retryUrl, keepRetry = keepRetry)
    }

    private suspend fun prepareOpen(
        call: AgentToolCall,
        args: JsonObject,
    ): PreparedAgentTool {
        val mode = when (args.string("mode").ifEmpty { "auto" }) {
            "auto" -> BrowserOpenMode.Auto
            "reader" -> BrowserOpenMode.Reader
            "visual" -> BrowserOpenMode.Visual
            else -> throw BrowserFailure("invalid_arguments", "mode must be auto, reader, or visual.")
        }
        if ("new_tab" in args && "new_window" in args) {
            throw BrowserFailure("invalid_arguments", "Use new_tab without the old new_window flag.")
        }
        val newTab = (args["new_tab"] ?: args["new_window"])?.let { flag ->
            (flag as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: throw BrowserFailure("invalid_arguments", "new_tab must be true or false.")
        } ?: false
        val previewEntry = args.string("preview_entry")
        val urlArgument = args.string("url")
        val hardReload = if ("hard_reload" in args) {
            (args["hard_reload"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: throw BrowserFailure("invalid_arguments", "hard_reload must be true or false.")
        } else false
        if (previewEntry.isBlank() && urlArgument.isBlank()) {
            throw BrowserFailure("browser_invalid_url", "browser_open needs a URL or a preview entry.")
        }
        return readOnly(call, ActionReplay.SingleAttempt) {
            requireCurrentAction()
            val url = if (previewEntry.isNotBlank()) {
                fun unavailable() = BrowserFailure("browser_preview_unavailable",
                    "Project preview needs preview_root and preview_entry from an open project plus the local preview server.")
                val preview = session.previewStarter ?: throw unavailable()
                markActionDispatched()
                preview.invoke(args.string("preview_root"), previewEntry) ?: throw unavailable()
            } else urlArgument
            val normalized = BrowserUrlPolicy.normalize(url)
            val preview = previewEntry.isNotBlank() || BrowserAuthGuard.isLoopback(normalized)
            val result = session.openForAgent(normalized, newTab, preview, mode, hardReload)
            value(call, buildJsonObject {
                put("url", result.url)
                put("title", result.title)
                put("chunks", result.chunks)
                put("needs_renderer", result.needsRenderer)
                put("tier", result.tier.name.lowercase())
                put("cap_mb", result.capMb)
                val loopback = BrowserAuthGuard.isLoopback(result.url)
                if (result.tier != BrowserTier.Normal || loopback) {
                        put("tier_note", BrowserGovernor.tierGuide(result.tier, loopback).summary)
                }
                result.httpStatus?.let { put("http_status", it) }
                result.httpWarning?.let { put("http_warning", it) }
                put("node_count", result.nodeCount)
                put("has_canvas", result.hasCanvas)
                put("js_enabled", result.jsEnabled)
                result.contentType?.let { put("content_type", it) }
                if (result.pdf) {
                    put("pdf", true)
                    result.pdfBytes?.let { put("size_bytes", it); put("pdf_bytes", it) }
                }
                result.note?.let { put("note", it) }
                result.searchFallbackFrom?.let {
                    put("search_fallback", true)
                    put("search_fallback_from", it)
                }
                put("viewport", buildJsonObject {
                    put("width", result.viewportWidth); put("height", result.viewportHeight)
                    put("css_width", result.cssViewportWidth); put("css_height", result.cssViewportHeight)
                    put("device_pixel_ratio", result.devicePixelRatio)
                })
                if (result.hardReloaded) put("hard_reloaded", true)
                result.staleModuleWarning?.let { put("stale_module_warning", it) }
                if (result.staleModules.isNotEmpty()) put("stale_modules", JsonArray(result.staleModules.map(::JsonPrimitive)))
                val visual = result.surface == BrowserSurface.Visual
                put("visual", visual)
                put("mode", if (visual) "visual" else "reader")
                result.text?.let {
                    put("text", it)
                    put("chunk", 0)
                    put("is_last", result.chunks <= 1)
                }
            }, "Opened  ${result.title.ifBlank { result.url }}")
        }
    }

    private suspend fun prepareKey(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val spec = try {
            BrowserKeyMapping.parse(args.string("key"), args.stringList("modifiers"))
        } catch (e: IllegalArgumentException) {
            throw BrowserFailure("invalid_arguments", e.message ?: "Unknown key.")
        }
        val selector = args.string("selector").takeIf { it.isNotBlank() }
        val action = when (args.string("action").ifBlank { "press" }) {
            "press" -> BrowserKeyAction.Press
            "down" -> BrowserKeyAction.Down
            "up" -> BrowserKeyAction.Up
            else -> throw BrowserFailure("invalid_arguments", "action must be press, down, or up.")
        }
        val hold = args.int("hold_ms") ?: 50
        if (hold !in 0..2_000) throw BrowserFailure("invalid_arguments", "hold_ms must be 0..2000.")
        val target = session.classifyKeyTarget(spec, selector)
        if (target.sensitive) {
            return failed(call, "browser_sensitive_field",
                "Rivet will not send keys to a password, one-time-code, or payment field. Type it yourself in the browser.")
        }
        if (!target.found) {
            return readOnly(call, ActionReplay.SingleAttempt) { key(call, spec, selector, action, hold) }
        }
        val riskyEnter = spec.key in setOf("Enter", " ") && target.risky
        if (!riskyEnter) return readOnly(call, ActionReplay.SingleAttempt) { key(call, spec, selector, action, hold) }
        return PreparedAgentTool(
            call,
            AgentApprovalRequest(call, "Approve page action",
                "Press ${spec.key} on \"${target.description.take(120)}\". It looks like a submit, send, publish, pay, or delete control."),
            effect = AgentToolEffect.BrowserAction,
            basicAutonomyRisk = BasicAutonomyRisk.Elevated,
        ) {
            try { key(call, spec, selector, action, hold) }
            catch (e: BrowserFailure) { failure(call, e.code, e.message) }
        }
    }

    private suspend fun key(
        call: AgentToolCall,
        spec: BrowserKeySpec,
        selector: String?,
        action: BrowserKeyAction,
        hold: Int,
    ): AgentToolResult {
        val result = session.pressKey(spec, selector, action, hold)
        return value(call, buildJsonObject {
            put("key", result.key)
            put("modifiers", JsonArray(result.modifiers.map(::JsonPrimitive)))
            put("action", result.action)
            put("dispatched", result.dispatched)
            put("url", result.url)
            put("changed", result.changed)
        }, "Pressed ${result.key}")
    }

    private suspend fun prepareClick(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val selector = args.string("selector").takeIf { it.isNotBlank() }
        val text = args.string("text").takeIf { it.isNotBlank() }
        if (selector == null && text == null) {
            throw BrowserFailure("invalid_arguments", "browser_click needs a selector or visible text.")
        }
        return prepareControl(call, BrowserControlQuery(selector, text))
    }

    private suspend fun prepareTap(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val x = args.int("x") ?: throw BrowserFailure("invalid_arguments", "browser_tap needs x.")
        val y = args.int("y") ?: throw BrowserFailure("invalid_arguments", "browser_tap needs y.")
        if (x !in 0..1000 || y !in 0..1000) {
            throw BrowserFailure("invalid_arguments", "browser_tap coordinates are 0..1000.")
        }
        return prepareControl(call, BrowserControlQuery(x = x, y = y))
    }

    private suspend fun prepareControl(call: AgentToolCall, query: BrowserControlQuery): PreparedAgentTool {
        val control = session.inspectControl(query, runId)
            ?: return failed(call, "browser_target",
                "Rivet couldn't verify that control. Read the page again before using it.")
        val verb = if (query.tap) "Tap" else "Click"
        val approval = if (control.target.risky) AgentApprovalRequest(
            call, "Approve page action",
            "$verb ${JsonPrimitive(control.target.description.take(120))} on ${control.page.origin}. " +
                "It looks like a submit, send, publish, pay, or delete control.",
            reviewAtGrant = { session.matchesControl(control) },
        ) else null
        return PreparedAgentTool(
            call, approval,
            effect = if (approval == null) AgentToolEffect.ReadOnly else AgentToolEffect.BrowserAction,
            basicAutonomyRisk = BasicAutonomyRisk.Elevated,
            replay = ActionReplay.SingleAttempt,
            validateTarget = { session.controlStillSelected(control) },
        ) {
            val before = session.currentUrl() to session.state.value.title
            try {
                val result = session.activateControl(control)
                visualValue(call, before, result, if (query.tap) "Tapped page" else "Clicked page control")
            } finally { session.afterInteraction() }
        }
    }

    private suspend fun swipe(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val x1 = args.int("x1") ?: 500
        val y1 = args.int("y1") ?: 800
        val x2 = args.int("x2") ?: 500
        val y2 = args.int("y2") ?: 200
        if (listOf(x1, y1, x2, y2).any { it !in 0..1000 }) {
            throw BrowserFailure("invalid_arguments", "browser_swipe coordinates are 0..1000.")
        }
        val before = session.currentUrl() to session.state.value.title
        try {
            val result = session.swipe(x1, y1, x2, y2)
            return visualValue(call, before, result, "Swiped page")
        } finally { session.afterInteraction() }
    }

    private fun visualValue(call: AgentToolCall, before: Pair<String, String>,
                            result: String, summary: String): AgentToolResult =
        value(call, buildJsonObject {
            put("result", result)
            put("url", session.currentUrl())
            put("changed", session.changeLine(before.first, before.second))
        }, summary)

    private suspend fun eval(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val expression = args.string("expression")
        if (expression.isBlank()) {
            throw BrowserFailure("invalid_arguments", "browser_eval needs a non-empty expression.")
        }
        if (expression.length > BrowserEvalPolicy.MAX_EXPRESSION_CHARS) {
            throw BrowserFailure("invalid_arguments",
                "expression is ${expression.length} chars; the limit is ${BrowserEvalPolicy.MAX_EXPRESSION_CHARS}.")
        }
        val timeout = args.int("timeout_ms") ?: 2_000
        if (timeout !in 100..5_000) {
            throw BrowserFailure("invalid_arguments", "timeout_ms must be 100..5000.")
        }
        val expected = args.string("expected_origin").takeIf { it.isNotBlank() }
        val result = session.eval(expression, expected, timeout.toLong())
        val payload = runCatching { org.json.JSONObject(result.content) }.getOrElse {
            throw BrowserFailure("browser_eval_exception",
                "The page returned an unreadable JS result. Retry with a simpler expression.")
        }
        if (!payload.optBoolean("ok", false)) {
            return failure(call, "browser_eval_exception", payload.optString("message", "The JS expression failed.")) {
                put("origin", payload.optString("origin", result.origin))
                put("name", payload.optString("name", "Error"))
                put("stack", payload.optString("stack", "").take(2_000))
                put("required_action", "Fix the JS expression or inspect page errors with browser_console.")
            }
        }
        return value(call, buildJsonObject {
            put("ok", true)
            put("origin", result.origin)
            put("type", payload.optString("type", "undefined"))
            when (val value = payload.opt("value")) {
                null -> put("value", JsonNull)
                is Boolean -> put("value", value)
                is Number -> put("value", value)
                is String -> put("value", value)
                else -> put("value", value.toString())
            }
            put("truncated", payload.optBoolean("truncated", false))
        }, "Evaluated browser JS")
    }

    private fun console(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val level = args.string("level").ifBlank { "all" }
        if (level !in setOf("all", "error", "warn", "log")) {
            throw BrowserFailure("invalid_arguments", "level must be all, error, warn, or log.")
        }
        val sinceId = (args.int("since_id") ?: 0).coerceAtLeast(0).toLong()
        val limit = args.int("limit") ?: 50
        if (limit !in 1..100) throw BrowserFailure("invalid_arguments", "limit must be 1..100.")
        val snapshot = session.console(level, sinceId, limit, args.bool("clear"))
        val result = snapshot.result
        return value(call, buildJsonObject {
            put("url", snapshot.url)
            put("renderer_alive", snapshot.rendererAlive)
            put("total_buffered", result.totalBuffered)
            put("error_count", result.errorCount)
            put("next_since_id", result.nextSinceId)
            put("truncated", result.truncated)
            put("page", snapshot.page)
            put("shader_diagnostics", shaderJson(snapshot.shader))
            snapshot.shader.firstError?.let { put("first_shader_error", it) }
            put("entries", JsonArray(result.entries.map { entry ->
                buildJsonObject {
                    put("id", entry.id)
                    put("level", entry.level.name.lowercase())
                    put("message", entry.message)
                    put("source", entry.source)
                    put("line", entry.line)
                }
            }))
        }, "Read browser console")
    }

    private suspend fun waitFor(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val condition = BrowserWaitCondition(
            args.string("selector").takeIf { it.isNotBlank() }, args.string("text").takeIf { it.isNotBlank() },
            args.string("url").takeIf { it.isNotBlank() }, args.bool("gone"), args.bool("network_idle"),
            args.string("js").takeIf { it.isNotBlank() },
        )
        val timeout = args.int("timeout_ms") ?: BrowserWaitLimits.DEFAULT_MS
        val poll = args.int("poll_ms") ?: BrowserWaitLimits.DEFAULT_POLL_MS
        if (timeout !in BrowserWaitLimits.MIN_MS..BrowserWaitLimits.MAX_MS) {
            throw BrowserFailure("invalid_arguments", "timeout_ms must be ${BrowserWaitLimits.MIN_MS}..${BrowserWaitLimits.MAX_MS}.")
        }
        if (poll !in 50..1_000) throw BrowserFailure("invalid_arguments", "poll_ms must be 50..1000.")
        val result = session.waitFor(condition, timeout.toLong(), poll.toLong())
        val details: JsonObjectBuilder.() -> Unit = {
            put("matched", result.matched)
            put("timed_out", !result.matched)
            put("elapsed_ms", result.elapsedMs)
            put("url", result.url)
            put("title", result.title)
            put("condition", result.condition)
        }
        return if (result.matched) value(call, buildJsonObject(details), "Browser condition matched")
        else failure(call, "browser_wait_timeout", "The condition was not met within ${timeout}ms.", details = details)
    }

    private suspend fun reset(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val reopen = args.boolOrNull("reopen") ?: true
        val clear = args.bool("clear_storage")
        val result = session.reset(reopen = reopen, clearStorage = clear)
        return value(call, buildJsonObject {
            put("reset", result.reset)
            put("renderer_killed", result.rendererKilled)
            put("storage_cleared", result.storageCleared)
            put("reopened", result.reopened)
            put("previous_url", result.previousUrl)
            put("url", result.url)
            put("title", result.title)
            put("viewport", buildJsonObject {
                put("width", result.viewportWidth); put("height", result.viewportHeight)
            })
            put("tier", result.tier.name.lowercase())
            put("alive", result.alive)
            result.detail?.let { put("detail", it) }
        }, if (result.reopened) "Reset and reopened browser" else "Reset browser")
    }

    private suspend fun status(call: AgentToolCall): AgentToolResult {
        val result = session.status()
        return value(call, buildJsonObject {
            put("alive", result.alive)
            put("healthy", result.healthy)
            put("renderer_alive", result.rendererAlive)
            put("reader_ready", result.readerReady)
            put("reader_capable", result.readerCapable)
            put("mode", result.mode)
            put("url", result.url)
            put("title", result.title)
            put("tier", result.tier.name.lowercase())
            put("cap_mb", result.capMb)
            put("memory", buildJsonObject {
                put("system_available_mib", result.systemAvailableMiB)
                put("rivet_process_pss_mib", result.ownPssMiB)
                // A same-UID peer or a drop in system headroom is not an identified renderer.
                put("renderer_pss_mib", JsonNull)
                put("pressure_estimate_mib", result.pressureEstimateMiB)
            })
            put("loopback_exempt", result.loopbackExempt)
            put("tier_allows", result.tierAllows)
            put("viewport", buildJsonObject {
                put("width", result.viewportWidth); put("height", result.viewportHeight)
                put("css_width", result.cssViewportWidth); put("css_height", result.cssViewportHeight)
                put("device_pixel_ratio", result.devicePixelRatio)
                put("source", result.viewportSource)
            })
            put("page_ready", result.pageReady)
            put("allow_js", result.allowJs)
            put("js_errors", result.jsErrors)
            put("last_error", result.lastError)
            put("frozen", result.frozen)
            result.documentHidden?.let { put("document_hidden", it) }
            result.visibilityState?.let { put("visibility_state", it) }
            result.frameCount?.let { put("frame_count", it) }
            result.lastFrameMs?.let { put("last_frame_ms", it) }
            result.sinceLastFrameMs?.let { put("since_last_frame_ms", it) }
            put("shader_diagnostics", shaderJson(result.shader))
            result.shader.firstError?.let { put("first_shader_error", it) }
            put("modal_blocked", result.modal != null)
            result.modal?.let { modal ->
                put("modal", buildJsonObject {
                    put("kind", modal.kind.name.lowercase())
                    put("message", modal.message)
                })
            }
            result.hint?.let { put("hint", it) }
        }, "Read browser status")
    }

    private suspend fun read(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val chunk = args.int("chunk") ?: 0
        val offset = args.int("offset")
        val visibleOnly = args.boolOrNull("visible_only") ?: true
        val result = try {
            session.read(chunk, visibleOnly, offset, runId)
        } catch (e: BrowserFailure) {
            if (e.code != "browser_needs_renderer") throw e
            session.escalateForRead()
            session.read(chunk, visibleOnly, offset, runId)
        }
        return value(call, buildJsonObject {
            put("url", result.url)
            put("title", result.title)
            put("chunk", result.chunk)
            put("total", result.total)
            put("anchor", result.anchor)
            put("text", result.text)
            put("is_last", result.isLast)
            put("refs", JsonArray(result.refs.map { ref -> buildJsonObject {
                put("ref", ref.token()); put("label", ref.label); put("tag", ref.tag)
            } }))
        }, "Read browser chunk ${result.chunk + 1}/${result.total}")
    }

    private suspend fun find(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val query = args.string("text")
        if (query.isBlank()) throw BrowserFailure("invalid_arguments", "browser_find needs text.")
        val found = try {
            session.findDetailed(query, runId)
        } catch (e: BrowserFailure) {
            if (e.code != "browser_needs_renderer") throw e
            session.escalateForRead()
            session.findDetailed(query, runId)
        }
        val hits = found.hits
        return value(call, buildJsonObject {
            put("query", query)
            put("hits", JsonArray(hits.map { hit -> buildJsonObject {
                put("snippet", hit.snippet); put("offset", hit.offset)
            } }))
            put("total", found.total)
            put("limited", found.limited)
            if (found.limited) put("next", "Showing the first ${hits.size} of ${found.total} matches; narrow the text to see more.")
        }, "Found ${hits.size} of ${found.total} in page")
    }

    private suspend fun type(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val field = args.string("field")
        val text = args.string("text")
        if (field.isBlank()) throw BrowserFailure("invalid_arguments", "browser_type needs a field selector or name.")
        val before = session.currentUrl() to session.state.value.title
        try {
            val result = session.type(field, text)
            return visualValue(call, before, result, "Typed into page field")
        } finally { session.afterInteraction() }
    }

    private suspend fun scroll(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val direction = args.string("direction").ifBlank { "down" }
        val amount = args.int("amount") ?: 1
        val before = session.currentUrl() to session.state.value.title
        try {
            val result = session.scroll(direction, amount)
            return visualValue(call, before, result, "Scrolled page")
        } finally { session.afterInteraction() }
    }

    private suspend fun back(call: AgentToolCall): AgentToolResult {
        val before = session.currentUrl() to session.state.value.title
        try {
            val url = session.back()
            return value(call, buildJsonObject {
                put("url", url); put("changed", session.changeLine(before.first, before.second))
            }, "Went back")
        } finally { session.afterInteraction() }
    }

    private fun close(call: AgentToolCall): AgentToolResult {
        session.endSession()
        return value(call, buildJsonObject { put("closed", true) }, "Closed visual browser")
    }

    private suspend fun shot(
        call: AgentToolCall,
        args: JsonObject,
        visionSupport: () -> VisionSupport,
    ): AgentToolResult {
        val frames = if ("frames" in args) {
            args.int("frames") ?: throw BrowserFailure("invalid_arguments", "frames must be an integer 0..120.")
        } else 0
        if (frames !in 0..120) {
            throw BrowserFailure("invalid_arguments", "frames must be an integer 0..120.")
        }
        val savePath = args.string("save_path").takeIf { it.isNotBlank() }?.let { raw ->
            val normalized = try {
                presentablePath(raw).value
            } catch (_: Exception) {
                throw BrowserFailure("invalid_arguments", "save_path must be a project-relative file path.")
            }
            val lower = normalized.lowercase()
            if (!lower.endsWith(".png") && !lower.endsWith(".webp")) {
                throw BrowserFailure("invalid_arguments", "save_path must end in .png or .webp.")
            }
            if (session.shotSaver == null) {
                throw BrowserFailure("browser_save_unavailable", "Open a project to save browser captures.")
            }
            normalized
        }
        try {
            val shot = session.screenshot(runId, frames, savePath)
            val attachment = VisionCapability.shotAttachment(visionSupport(), shot.path)
            return value(call, buildJsonObject {
                put("path", shot.path)
                put("mime", shot.mime)
                put("width", shot.width)
                put("height", shot.height)
                put("device_pixel_ratio", shot.devicePixelRatio)
                put("css_width", shot.cssViewportWidth)
                put("css_height", shot.cssViewportHeight)
                put("viewport", buildJsonObject {
                    put("width", shot.viewportWidth); put("height", shot.viewportHeight)
                    put("css_width", shot.cssViewportWidth); put("css_height", shot.cssViewportHeight)
                    put("device_pixel_ratio", shot.devicePixelRatio)
                })
                put("canvas_count", shot.canvasCount)
                put("canvases_captured", shot.canvasesCaptured)
                shot.canvasWarning?.let { put("canvas_warning", it) }
                put("frozen", shot.frozen)
                if (frames > 0) {
                    put("frames_requested", shot.framesRequested)
                    put("frames_rendered", shot.framesRendered)
                }
                shot.projectPath?.let { put("project_path", it); put("project_mime", shot.mime) }
                put("vision_attached", attachment.attached)
                attachment.note?.let { put("vision_note", it) }
            }, "Captured browser viewport", attachment.imagePath, attachment.imageMime)
        } finally { session.afterInteraction() }
    }

    private fun shaderJson(shader: BrowserShaderDiagnostics) = buildJsonObject {
        put("first_error", shader.firstError?.let(::JsonPrimitive) ?: JsonNull)
        put("compile_errors", shader.compileErrors)
        put("link_errors", shader.linkErrors)
        put("webgl_error_count", shader.webglErrorCount)
        put("context_lost", shader.contextLost)
        put("errors", JsonArray(shader.errors.map(::JsonPrimitive)))
    }

    private suspend fun saveFirefoxShot(savePath: String, bytes: ByteArray): String {
        val saver = session.shotSaver
            ?: throw BrowserFailure("browser_save_unavailable", "Open a project to save browser captures.")
        return try {
            saver(savePath, bytes)
        } catch (e: ActionNoLongerAuthorized) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw BrowserFailure("browser_save_failed",
                "The capture was taken but couldn't be saved to the project.")
        }
    }

    private fun readOnly(call: AgentToolCall, replay: ActionReplay = ActionReplay.ReadOnly,
                         action: suspend () -> AgentToolResult) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, replay = replay) {
            try { action() } catch (e: BrowserFailure) {
                failure(call, e.code, e.message)
            }
        }

    private fun failed(call: AgentToolCall, code: String, message: String) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { failure(call, code, message) }

    private fun failure(
        call: AgentToolCall,
        code: String,
        message: String,
        requiredAction: String? = AgentToolError.action(code),
        details: JsonObjectBuilder.() -> Unit = {},
    ): AgentToolResult {
        val (url, title) = session.errorPageIdentity()
        val content = buildJsonObject {
            put("error", code)
            put("detail", message)
            if (call.name == "browser_upload") {
                BrowserEvalPolicy.originOf(url)?.let { put("origin", it) }
            } else {
                put("url", url)
                put("title", title)
            }
            requiredAction?.let { put("required_action", it) }
            details()
        }
        return AgentToolResult(call.id, call.name, content.toString(), true, "Failed  ${call.name}")
    }

    private fun value(
        call: AgentToolCall,
        value: JsonObject,
        summary: String,
        imagePath: String? = null,
        imageMime: String? = null,
    ) = AgentToolResult(
        call.id, call.name, value.toString(),
        summary = summary, imagePath = imagePath, imageMime = imageMime,
    )

    private fun JsonObject.primitive(key: String): JsonPrimitive? {
        val value = this[key] ?: return null
        return value as? JsonPrimitive
            ?: throw BrowserFailure("invalid_arguments", "$key must be a single JSON value.")
    }

    private fun JsonObject.string(key: String): String = primitive(key)?.content.orEmpty()
    private fun JsonObject.bool(key: String): Boolean = boolOrNull(key) == true
    private fun JsonObject.boolOrNull(key: String): Boolean? = primitive(key)?.content?.toBooleanStrictOrNull()
    private val JsonPrimitive.booleanOrNull: Boolean? get() = content.toBooleanStrictOrNull()
    private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull
    private fun JsonObject.stringList(key: String): List<String> {
        val value = this[key] ?: return emptyList()
        val array = value as? JsonArray
            ?: throw BrowserFailure("invalid_arguments", "$key must be an array.")
        return array.map {
            (it as? JsonPrimitive)?.content
                ?: throw BrowserFailure("invalid_arguments", "$key must contain strings.")
        }
    }

    companion object {
        private val cardObservers = setOf("browser_status", "browser_console")

        val NAMES = setOf("browser_open", "browser_upload", "browser_eval", "browser_console", "browser_key", "browser_wait_for", "browser_reset", "browser_status", "browser_read", "browser_find", "browser_click",
            "browser_type", "browser_scroll", "browser_back", "browser_shot", "browser_close",
            "browser_tap", "browser_swipe")

        private val string = buildJsonObject { put("type", "string") }
        private val integer = buildJsonObject { put("type", "integer"); put("minimum", 0) }
        private val coordinate = buildJsonObject {
            put("type", "integer"); put("minimum", 0); put("maximum", 1000)
        }
        private val boolean = buildJsonObject { put("type", "boolean") }

        private fun schema(required: List<String>, vararg fields: Pair<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { fields.forEach { (name, value) -> put(name, value) } })
            // JSON Schema's absent required is the same empty set without paying for it on every turn.
            if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
            put("additionalProperties", false)
        }

        val definitions = listOf(
            AgentToolDefinition("browser_open",
                "Open URL/search in this tab; new_tab adds one. Give url, or preview_root with preview_entry. Auto reads public pages and renders previews. Visual for JS/logins; reader for raw text; hard_reload busts cache.",
                schema(emptyList(), "url" to string, "mode" to buildJsonObject {
                    put("type", "string"); put("enum", JsonArray(listOf("auto", "reader", "visual").map(::JsonPrimitive)))
                }, "new_tab" to buildJsonObject { put("type", "boolean"); put("default", false) },
                    "preview_root" to string, "preview_entry" to string, "hard_reload" to boolean),
                guidance = com.kaiser.rivet.agent.ToolGuidance.UNTRUSTED_WEB),
            AgentToolDefinition("browser_upload", "Offer workspace or inbox files to a file input; read the page to verify.",
                schema(listOf("selector", "paths"), "selector" to string, "paths" to buildJsonObject {
                    put("type", "array"); put("items", string)
                })),
            AgentToolDefinition("browser_eval",
                "Run sync same-origin JS; browser_wait_for handles async state.",
                schema(listOf("expression"), "expression" to string,
                    "expected_origin" to string,
                    "timeout_ms" to buildJsonObject {
                        put("type", "integer"); put("minimum", 100); put("maximum", 5000)
                    })),
            AgentToolDefinition("browser_console",
                "Read console/errors; page by next_since_id. clear removes returned entries.",
                schema(emptyList(), "level" to buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(listOf("all", "error", "warn", "log").map(::JsonPrimitive)))
                }, "since_id" to integer,
                    "limit" to buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 100) },
                    "clear" to boolean)),
            AgentToolDefinition("browser_key",
                "Press W3C key/combo on focus, selector or #ref. Sensitive fields blocked.",
                schema(listOf("key"), "key" to string,
                    "modifiers" to buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                    },
                    "selector" to string, "action" to string,
                    "hold_ms" to buildJsonObject {
                        put("type", "integer"); put("minimum", 0); put("maximum", 2000)
                    })),
            AgentToolDefinition("browser_wait_for",
                "Wait for all: visible selector/text (gone: absent), exact URL, 500 ms network idle, JS. Pass at least one condition. 30 s default, 120 max. No run_command polling.",
                schema(emptyList(), "selector" to string, "text" to string, "url" to string, "gone" to boolean,
                    "network_idle" to boolean, "js" to string,
                    "timeout_ms" to buildJsonObject {
                        put("type", "integer"); put("minimum", BrowserWaitLimits.MIN_MS); put("maximum", BrowserWaitLimits.MAX_MS)
                    },
                    "poll_ms" to buildJsonObject {
                        put("type", "integer"); put("minimum", 50); put("maximum", 1000)
                    })),
            AgentToolDefinition("browser_reset",
                "Rebuild renderer. reopen restores URL; clear_storage deletes cookies and storage.",
                schema(emptyList(), "reopen" to boolean, "clear_storage" to boolean)),
            AgentToolDefinition("browser_status",
                "Viewport, renderer, tier (normal|strictdiet|readerfirst|norenderer). If stuck: browser_reset.",
                schema(emptyList())),
            AgentToolDefinition("browser_read",
                "Read chunk (from 0); browser_find offset overrides it. Hidden text only if the user asks.",
                schema(emptyList(), "chunk" to integer, "offset" to integer, "visible_only" to boolean)),
            AgentToolDefinition("browser_find",
                "Find text; return snippets and offsets.",
                schema(listOf("text"), "text" to string)),
            AgentToolDefinition("browser_click",
                "Click CSS selector, #ref or visible text (pass selector or text). Sensitive actions can require approval. Use browser_tap for coordinates.",
                schema(emptyList(), "selector" to string, "text" to string)),
            AgentToolDefinition("browser_type",
                "Type by selector/name. The user enters sensitive data.",
                schema(listOf("field", "text"), "field" to string, "text" to string)),
            AgentToolDefinition("browser_scroll",
                "Scroll page up/down 1–5 viewport heights. Use browser_swipe for coordinate drags.",
                schema(emptyList(), "direction" to buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(listOf("up", "down").map(::JsonPrimitive)))
                    put("default", "down")
                }, "amount" to buildJsonObject {
                    put("type", "integer"); put("minimum", 1); put("maximum", 5); put("default", 1)
                })),
            AgentToolDefinition("browser_back",
                "Go back in this tab.",
                schema(emptyList())),
            AgentToolDefinition("browser_shot",
                "Capture viewport incl. canvases; frames steps rAF; save_path saves PNG/WebP. Vision-capable models get an image; text-only: vision_attached=false.",
                schema(emptyList(), "frames" to buildJsonObject {
                    put("type", "integer"); put("minimum", 0); put("maximum", 120)
                }, "save_path" to string)),
            AgentToolDefinition("browser_close",
                "Close visual browser and release renderer.",
                schema(emptyList())),
            AgentToolDefinition("browser_tap",
                "Tap x,y in 0..1000 viewport coordinates. Sensitive actions can require approval. Use browser_click for selector, ref or text.",
                schema(listOf("x", "y"), "x" to coordinate, "y" to coordinate)),
            AgentToolDefinition("browser_swipe",
                "Swipe between 0..1000 viewport points. Use browser_scroll for page scrolling.",
                schema(listOf("x1", "y1", "x2", "y2"), "x1" to coordinate, "y1" to coordinate,
                    "x2" to coordinate, "y2" to coordinate)),
        )
    }
}

/** The renderer processes one tool action at a time. Waiting is cancellable. */
class BrowserDrivingLease {
    private val driving = kotlinx.coroutines.sync.Mutex()

    internal fun wrap(@Suppress("UNUSED_PARAMETER") owner: String, prepared: PreparedAgentTool): PreparedAgentTool {
        if (prepared.call.name !in DRIVING_TOOLS) return prepared
        return prepared.withExecute { driving.withLock { prepared.execute() } }
    }

    companion object {
        private val DRIVING_TOOLS = setOf(
            "browser_open",
            "browser_upload",
            "browser_eval",
            "browser_key",
            "browser_wait_for",
            "browser_reset",
            "browser_click",
            "browser_type",
            "browser_scroll",
            "browser_back",
            "browser_tap",
            "browser_swipe",
            "browser_shot",
            "browser_close",
        )
    }
}

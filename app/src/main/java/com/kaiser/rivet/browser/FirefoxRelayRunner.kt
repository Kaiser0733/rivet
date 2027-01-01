package com.kaiser.rivet.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.BasicAutonomyRisk
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Drives the paired Firefox WebExtension over the loopback relay using the same tool contracts as BrowserTools. */
internal class FirefoxRelayRunner(
    private val context: Context,
    private val link: FirefoxRelayLink,
    private val projectKey: String,
    private val saveShot: (suspend (String, ByteArray) -> String)? = null,
    private val pacer: FirefoxRelayPacer = FirefoxRelayPacer(),
) {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    suspend fun prepare(call: AgentToolCall, visionSupport: () -> VisionSupport = { VisionSupport.Unknown }): PreparedAgentTool? {
        if (call.name !in BrowserTools.NAMES) return null
        return try {
            val args = parseArgs(call)
            when (call.name) {
                "browser_open" -> prepareOpen(call, args)
                "browser_read" -> readOnly(call) { read(call, args) }
                "browser_find" -> readOnly(call) { find(call, args) }
                "browser_status" -> readOnly(call) { status(call) }
                "browser_click" -> prepareControl(call, args, tap = false)
                "browser_tap" -> prepareControl(call, args, tap = true)
                "browser_type" -> prepareType(call, args)
                "browser_key" -> prepareKey(call, args)
                "browser_scroll" -> prepareScroll(call, args)
                "browser_back" -> readOnly(call, ActionReplay.SingleAttempt) { back(call) }
                "browser_swipe" -> prepareSwipe(call, args)
                "browser_eval" -> readOnly(call, ActionReplay.SingleAttempt) { eval(call, args) }
                "browser_wait_for" -> readOnly(call) { waitFor(call, args) }
                "browser_console" -> readOnly(call) { console(call, args) }
                "browser_shot" -> readOnly(call, ActionReplay.SingleAttempt) { shot(call, args, visionSupport) }
                "browser_close" -> readOnly(call, ActionReplay.SingleAttempt) { close(call) }
                "browser_reset" -> prepareReset(call, args)
                "browser_upload" -> failedTool(call, "browser_upload_unavailable",
                    "File upload in Firefox isn't supported yet. Switch to the built-in browser to upload files.")
                else -> null
            }
        } catch (e: BrowserFailure) {
            failedTool(call, e.code, e.message)
        } catch (_: Exception) {
            failedTool(call, "invalid_arguments", "The browser tool arguments were invalid.")
        }
    }

    private fun parseArgs(call: AgentToolCall): JsonObject =
        runCatching { json.parseToJsonElement(call.arguments.ifBlank { "{}" }).jsonObject }
            .getOrElse { throw BrowserFailure("invalid_arguments", "The browser tool arguments are not JSON.") }

    private suspend fun rejectCaptchaPage() {
        val url = cachedPageInfo()?.first ?: runCatching { currentPageInfo().first }.getOrNull()
        if (BrowserSearchPolicy.isCaptchaUrl(url)) throw BrowserSearchPolicy.captchaFailure(url)
    }

    private fun readOnly(call: AgentToolCall, replay: ActionReplay = ActionReplay.ReadOnly,
                         action: suspend () -> AgentToolResult) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, replay = replay) { safe(call, action) }

    private suspend fun safe(call: AgentToolCall, block: suspend () -> AgentToolResult): AgentToolResult {
        return try {
            requireCurrentAction()
            block()
        } catch (e: BrowserFailure) {
            when (e.code) {
                "browser_stopped" -> stoppedResult(call, e.message)
                else -> failure(call, e.code, e.message)
            }
        } catch (stopped: ActionNoLongerAuthorized) {
            throw stopped
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure(call, "browser_error", "The browser action could not finish in Firefox.")
        }
    }

    private suspend fun callLink(op: String, args: org.json.JSONObject, timeoutMs: Long = 35_000): org.json.JSONObject {
        val result = link.execute(op, args, timeoutMs)
        if (!result.ok) {
            val detail = result.body.optString("detail").ifBlank { result.code }
            throw BrowserFailure(result.code, detail)
        }
        return result.body
    }

    private suspend fun runScript(script: String, timeoutMs: Long = 30_000, mainWorld: Boolean = false): String {
        val body = callLink("script", org.json.JSONObject()
            .put("script", script).put("main_world", mainWorld), timeoutMs)
        return body.optString("result", "")
    }

    private suspend fun currentPageInfo(): Pair<String, String> {
        val status = runCatching { callLink("status", org.json.JSONObject(), 8_000) }.getOrNull()
            ?: link.snapshot()
        return (status?.optString("url").orEmpty()) to (status?.optString("title").orEmpty())
    }

    private fun cachedPageInfo(): Pair<String, String>? {
        val status = link.snapshot() ?: return null
        return status.optString("url") to status.optString("title")
    }

    private fun prepareOpen(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val mode = args.str("mode").ifEmpty { "auto" }
        if (mode !in setOf("auto", "reader", "visual")) {
            throw BrowserFailure("invalid_arguments", "mode must be auto, reader, or visual.")
        }
        if ("new_tab" in args && "new_window" in args) {
            throw BrowserFailure("invalid_arguments", "Use new_tab without the old new_window flag.")
        }
        val newTab = (args["new_tab"] ?: args["new_window"])?.let { flag ->
            (flag as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
                ?: throw BrowserFailure("invalid_arguments", "new_tab must be true or false.")
        } ?: false
        val previewEntry = args.str("preview_entry")
        val urlArg = args.str("url")
        val hardReload = if ("hard_reload" in args) {
            (args["hard_reload"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull()
                ?: throw BrowserFailure("invalid_arguments", "hard_reload must be true or false.")
        } else false
        if (hardReload) {
            throw BrowserFailure("invalid_arguments",
                "hard_reload is only supported by the built-in browser for project previews.")
        }
        if (previewEntry.isNotBlank()) {
            return failedTool(call, "browser_preview_unavailable",
                "Project previews run in the built-in browser. Switch browsers in Settings to use a project preview.")
        }
        if (urlArg.isBlank()) throw BrowserFailure("browser_invalid_url", "browser_open needs a URL or a preview entry.")
        val normalized = try { BrowserUrlPolicy.normalize(urlArg) } catch (_: Exception) {
            throw BrowserFailure("browser_invalid_url", "browser_open needs a valid URL or search words.")
        }
        return readOnly(call, ActionReplay.SingleAttempt) {
            pacer.beforeAction()
            markActionDispatched()
            var opened = callLink("open", org.json.JSONObject()
                .put("url", normalized).put("new_tab", newTab).put("timeout_ms", 25_000), 35_000)
            var url = opened.optString("url", normalized)
            var dom = opened.optJSONObject("dom")
            var html = dom?.optString("html").orEmpty()
            var searchFallbackFrom: String? = null
            val fallback = BrowserSearchPolicy.fallbackForCaptcha(normalized, url, html)
            if (fallback != null) {
                searchFallbackFrom = url
                opened = callLink("open", org.json.JSONObject()
                    .put("url", fallback).put("new_tab", false).put("timeout_ms", 25_000), 35_000)
                url = opened.optString("url", fallback)
                dom = opened.optJSONObject("dom")
                html = dom?.optString("html").orEmpty()
            }
            val contentType = dom?.optString("content_type")?.takeIf { it.isNotBlank() }
            val pdf = BrowserContent.isPdf(contentType, url, text = html.takeIf { BrowserContent.startsWithPdf(it) })
            val domTitle = opened.optString("title").ifBlank { dom?.optString("title").orEmpty() }
            val title = domTitle.ifBlank { url }
            val note = if (pdf) BrowserContent.note(url, title, contentType ?: BrowserContent.PDF_MIME, null) else null
            val document = if (note != null) {
                ReaderDocument(url, title, note, ReaderExtractor.chunk(note, title, source = true), false)
            } else ReaderExtractor.extract(html, url, true)
            val nodeCount = dom?.optJSONArray("refs")?.length() ?: 0
            val vw = opened.optJSONObject("viewport")?.optInt("width") ?: 0
            val vh = opened.optJSONObject("viewport")?.optInt("height") ?: 0
            val dpr = dom?.optDouble("dpr", 0.0)?.takeIf { it > 0.0 } ?: 0.0
            val cssW = dom?.optInt("w", 0)?.takeIf { it > 0 }
                ?: if (dpr > 0.0 && vw > 0) (vw / dpr).toInt() else 0
            val cssH = dom?.optInt("h", 0)?.takeIf { it > 0 }
                ?: if (dpr > 0.0 && vh > 0) (vh / dpr).toInt() else 0
            val hasCanvas = dom?.optString("html")?.contains("<canvas", ignoreCase = true) == true
            val captcha = BrowserSearchPolicy.isCaptcha(url, html)
            val value = buildJsonObject {
                put("url", url)
                put("title", title)
                put("chunks", document.chunks.size.coerceAtLeast(1))
                put("needs_renderer", false)
                put("tier", "normal")
                put("cap_mb", 0)
                put("node_count", nodeCount)
                put("has_canvas", hasCanvas)
                put("js_enabled", true)
                put("viewport", buildJsonObject {
                    put("width", vw); put("height", vh)
                    put("css_width", cssW); put("css_height", cssH)
                    put("device_pixel_ratio", dpr)
                    put("source", if (vw > 0 && vh > 0) "renderer" else "none")
                })
                put("visual", true)
                put("mode", "visual")
                contentType?.let { put("content_type", it) }
                if (pdf) {
                    put("pdf", true)
                    put("note", note.orEmpty())
                }
                searchFallbackFrom?.let {
                    put("search_fallback", true)
                    put("search_fallback_from", it)
                    put("note", "Google's unusual-traffic captcha was replaced with a DuckDuckGo search.")
                }
                if (captcha && fallback == null) {
                    put("captcha", true)
                    put("page_warning", "Google showed its unusual-traffic captcha (/sorry). Read will report browser_captcha; do not retry this URL.")
                }
                if (document.text.isNotBlank()) {
                    put("text", document.chunks.firstOrNull()?.text ?: document.text)
                    put("chunk", 0)
                    put("is_last", document.chunks.size <= 1)
                } else if (opened.optString("dom_error").isNotBlank()) {
                    val domError = opened.optString("dom_error")
                    put("dom_error", domError)
                    opened.optString("dom_error_detail").takeIf { it.isNotBlank() }?.let { put("dom_error_detail", it) }
                    AgentToolError.action(domError)?.let { put("required_action", it) }
                } else if (opened.optString("notice") == "failed" || opened.optString("notice") == "blocked") {
                    put("page_warning", "Firefox reported a load problem for this page.")
                }
            }
            valueResult(call, value, "Opened  ${url.ifBlank { normalized }}".let {
                if (title.isNotBlank()) "Opened  $title" else it
            })
        }
    }

    private suspend fun readDom(): org.json.JSONObject {
        val raw = try {
            runScript(BrowserDomScripts.readDom())
        } catch (failure: BrowserFailure) {
            val url = cachedPageInfo()?.first ?: runCatching { currentPageInfo().first }.getOrNull()
            if (BrowserSearchPolicy.isCaptchaUrl(url)) throw BrowserSearchPolicy.captchaFailure(url)
            throw failure
        }
        return runCatching { org.json.JSONObject(raw) }.getOrElse {
            val url = cachedPageInfo()?.first ?: runCatching { currentPageInfo().first }.getOrNull()
            if (BrowserSearchPolicy.isCaptchaUrl(url)) throw BrowserSearchPolicy.captchaFailure(url)
            throw BrowserFailure("browser_eval_failed", "Firefox returned an unreadable page snapshot.")
        }
    }

    private suspend fun read(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val dom = readDom()
        val url = dom.optString("url")
        val title = dom.optString("title")
        val html = dom.optString("html")
        if (BrowserSearchPolicy.isCaptcha(url, html)) throw BrowserSearchPolicy.captchaFailure(url)
        val contentType = dom.optString("content_type").takeIf { it.isNotBlank() }
        if (BrowserContent.isPdf(contentType, url, text = html.takeIf { BrowserContent.startsWithPdf(it) })) {
            val note = BrowserContent.note(url, title, contentType ?: BrowserContent.PDF_MIME, null)
            return valueResult(call, buildJsonObject {
                put("url", url)
                put("title", title)
                put("chunk", 0)
                put("total", 1)
                put("anchor", title)
                put("text", note)
                put("is_last", true)
                put("content_type", contentType ?: BrowserContent.PDF_MIME)
                put("pdf", true)
                put("note", note)
                put("refs", JsonArray(emptyList()))
            }, "Read PDF document note")
        }
        val document = ReaderExtractor.extract(html, url, args.boolOrNull("visible_only") ?: true)
        if (document.text.isBlank()) throw BrowserFailure("browser_empty", "This page has no readable text.")
        val chunk = args.int("chunk") ?: 0
        val index = (args["offset"] as? JsonPrimitive)?.intOrNull?.let { offset ->
            ReaderExtractor.chunkIndexForOffset(document.text.length, offset)
        } ?: chunk
        if (index !in document.chunks.indices) {
            throw BrowserFailure("browser_chunk_out_of_range",
                "Chunk $chunk is outside 0..${document.chunks.lastIndex}.")
        }
        val selected = document.chunks[index]
        val refs = dom.optJSONArray("refs") ?: org.json.JSONArray()
        return valueResult(call, buildJsonObject {
            put("url", document.url)
            put("title", document.title)
            put("chunk", index)
            put("total", document.chunks.size)
            put("anchor", selected.anchor)
            put("text", selected.text)
            put("is_last", index == document.chunks.lastIndex)
            put("refs", JsonArray((0 until refs.length()).map { i ->
                val row = refs.optJSONObject(i) ?: org.json.JSONObject()
                buildJsonObject {
                    put("ref", "#${i + 1}")
                    put("label", row.optString("label"))
                    put("tag", row.optString("tag"))
                }
            }))
        }, "Read browser chunk ${index + 1}/${document.chunks.size}")
    }

    private suspend fun find(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val query = args.str("text")
        if (query.isBlank()) throw BrowserFailure("invalid_arguments", "browser_find needs text.")
        val dom = readDom()
        val document = ReaderExtractor.extract(dom.optString("html"), dom.optString("url"), true)
        val found = ReaderExtractor.findDetailed(document.text, query)
        return valueResult(call, buildJsonObject {
            put("query", query)
            put("hits", JsonArray(found.hits.map { hit -> buildJsonObject {
                put("snippet", hit.snippet); put("offset", hit.offset)
            } }))
            put("total", found.total)
            put("limited", found.limited)
            if (found.limited) put("next", "Showing the first ${found.hits.size} of ${found.total} matches; narrow the text to see more.")
        }, "Found ${found.hits.size} of ${found.total} in page")
    }

    private suspend fun status(call: AgentToolCall): AgentToolResult {
        val report = link.statusReport()
        if (report.link != BrowserLink.READY) {
            return failure(call, report.link.toolCode(), report.link.message) {
                put("firefox_state", report.state)
                put("paired", report.paired)
                put("connected", report.connected)
            }
        }
        val body = report.body
        val connected = report.connected
        val vw = body?.optJSONObject("viewport")?.optInt("width") ?: 0
        val vh = body?.optJSONObject("viewport")?.optInt("height") ?: 0
        val probe = if (connected) probeOf(body) else null
        val frozen = probe?.frozenNow() == true
        val healthy = (body?.optBoolean("healthy", connected) ?: false) && !frozen
        val statusDetail = body?.optString("status_detail")?.takeIf { it.isNotBlank() }
        val hiddenHint = when {
            probe?.hidden == true -> "The page is frozen: document.hidden=true, so animation frames are paused."
            frozen -> "The page is frozen: no frame painted recently. Retry after it paints or use browser_shot(frames=1)."
            else -> null
        }
        val hint = when {
            !healthy && hiddenHint != null -> hiddenHint
            !healthy && statusDetail != null -> statusDetail
            !healthy -> "Firefox didn't pass its page health check. Reload the page in Firefox."
            body?.optBoolean("alive", false) == false ->
                "Firefox needs a moment. Retry the browser action."
            else -> null
        }
        val dpr = probe?.devicePixelRatio?.takeIf { it > 0.0 } ?: 0.0
        val cssW = probe?.cssWidth?.takeIf { it > 0 }
            ?: if (dpr > 0.0 && vw > 0) (vw / dpr).toInt() else 0
        val cssH = probe?.cssHeight?.takeIf { it > 0 }
            ?: if (dpr > 0.0 && vh > 0) (vh / dpr).toInt() else 0
        val tabCount = body?.optInt("tab_count", 0) ?: 0
        val hasTab = connected && tabCount > 0
        val alive = hasTab && (body?.optBoolean("alive", false) ?: false)
        val loading = body?.optBoolean("loading", false) ?: false
        val readerReady = hasTab && !loading
        val pageHealthy = if (!hasTab) false else healthy
        val statusHint = when {
            !hasTab -> "No agent tab is open. Use browser_open to open a page."
            else -> hint
        }
        val shader = probe?.shader
        return valueResult(call, buildJsonObject {
            put("firefox_state", report.state)
            put("paired", report.paired)
            put("connected", connected)
            put("alive", alive)
            put("healthy", pageHealthy)
            put("renderer_alive", alive)
            put("reader_ready", readerReady)
            put("reader_capable", hasTab)
            statusDetail?.let { put("status_detail", it) }
            put("mode", "firefox")
            put("backend", "firefox")
            put("url", body?.optString("url").orEmpty())
            put("title", body?.optString("title").orEmpty())
            put("tier", "normal")
            put("cap_mb", 0)
            put("tab_count", body?.optInt("tab_count", 0) ?: 0)
            body?.optJSONArray("tabs")?.let { tabs ->
                put("tabs", JsonArray((0 until tabs.length()).map { index ->
                    val row = tabs.optJSONObject(index) ?: org.json.JSONObject()
                    buildJsonObject {
                        put("id", row.optInt("id"))
                        put("title", row.optString("title"))
                        put("url", row.optString("url"))
                        put("active", row.optBoolean("active"))
                    }
                }))
            }
            put("viewport", buildJsonObject {
                put("width", vw); put("height", vh)
                put("css_width", cssW); put("css_height", cssH)
                put("device_pixel_ratio", dpr)
                put("source", if (vw > 0 && vh > 0) "renderer" else "none")
            })
            put("page_ready", hasTab && !loading)
            put("allow_js", true)
            put("frozen", frozen)
            probe?.hidden?.let { put("document_hidden", it) }
            probe?.visibilityState?.let { put("visibility_state", it) }
            probe?.frameCount?.let { put("frame_count", it) }
            probe?.lastFrameMs?.let { put("last_frame_ms", it) }
            probe?.sinceLastFrameMs?.let { put("since_last_frame_ms", it) }
            shader?.let {
                put("shader_diagnostics", shaderJson(it))
                it.firstError?.let { error -> put("first_shader_error", error) }
            }
            if (!connected) put("detail", report.link.message)
            statusHint?.let { put("hint", it) }
        }, "Read browser status")
    }

    private suspend fun inspectControl(selector: String?, text: String?, x: Int?, y: Int?): org.json.JSONObject {
        val raw = runScript(BrowserDomScripts.inspect(selector, text, x, y))
        return runCatching { org.json.JSONObject(raw) }.getOrElse { org.json.JSONObject() }
    }

    private suspend fun controlMatches(signature: String, selector: String?, text: String?, x: Int?, y: Int?): Boolean {
        if (signature.isBlank()) return false
        val found = runCatching { inspectControl(selector, text, x, y) }.getOrNull() ?: return false
        return found.optBoolean("found") && found.optString("signature") == signature
    }

    private suspend fun prepareControl(call: AgentToolCall, args: JsonObject, tap: Boolean): PreparedAgentTool {
        val selector = args.str("selector").takeIf { it.isNotBlank() }
        val text = args.str("text").takeIf { it.isNotBlank() }
        val x = args.int("x")
        val y = args.int("y")
        if (tap) {
            if (x == null || y == null) throw BrowserFailure("invalid_arguments", "browser_tap needs x and y.")
            if (x !in 0..1000 || y !in 0..1000) {
                throw BrowserFailure("invalid_arguments", "browser_tap coordinates are 0..1000.")
            }
        } else if (selector == null && text == null) {
            throw BrowserFailure("invalid_arguments", "browser_click needs a selector or visible text.")
        }
        rejectCaptchaPage()
        val target = inspectControl(selector, text, x, y)
        if (!target.optBoolean("found")) {
            return failedTool(call, "browser_target",
                "Rivet couldn't verify that control. Read the page again before using it.")
        }
        val signature = target.optString("signature")
        val description = target.optString("description")
        val origin = target.optString("origin")
        val verb = if (tap) "Tap" else "Click"
        val approval = if (target.optBoolean("risky")) AgentApprovalRequest(
            call, "Approve page action",
            "$verb \"${description.take(120)}\" on $origin. It looks like a submit, send, publish, pay, or delete control.",
        ) else null
        val effect = if (approval == null) AgentToolEffect.ReadOnly else AgentToolEffect.BrowserAction
        return PreparedAgentTool(call, approval, effect = effect, basicAutonomyRisk = BasicAutonomyRisk.Elevated,
            replay = ActionReplay.SingleAttempt,
            validateTarget = { controlMatches(signature, selector, text, x, y) }) {
            safe(call) {
                rejectCaptchaPage()
                val before = cachedPageInfo() ?: currentPageInfo()
                val (beforeUrl, beforeTitle) = before
                pacer.beforeAction()
                markActionDispatched()
                val raw = runScript(BrowserDomScripts.act(selector, text, x, y, signature))
                val acted = runCatching { org.json.JSONObject(raw) }.getOrNull()
                if (acted?.optBoolean("ok", false) != true) {
                    val code = acted?.optString("error") ?: "browser_target"
                    if (code == "approval_changed") {
                        throw BrowserFailure("approval_changed", "The page or control changed. Nothing was sent. Check the page again.")
                    }
                    throw BrowserFailure("browser_target", "Rivet couldn't activate that control. Read the page again.")
                }
                val after = currentPageInfo()
                valueResult(call, buildJsonObject {
                    put("result", "{\"clicked\":true}")
                    put("url", after.first)
                    put("changed", changeLine(beforeUrl, beforeTitle, after.first, after.second))
                }, if (tap) "Tapped page" else "Clicked page control")
            }
        }
    }

    private suspend fun prepareType(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val field = args.str("field")
        val text = args.str("text")
        if (field.isBlank()) throw BrowserFailure("invalid_arguments", "browser_type needs a field selector or name.")
        return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly,
            replay = ActionReplay.SingleAttempt) {
            safe(call) {
                rejectCaptchaPage()
                val before = cachedPageInfo() ?: currentPageInfo()
                val (beforeUrl, beforeTitle) = before
                pacer.beforeAction()
                markActionDispatched()
                val clean = runScript(BrowserFieldResolver.script(field, text, includeSelector = true))
                val error = runCatching { org.json.JSONObject(clean).optString("error") }.getOrNull()
                if (error == "sensitive") {
                    throw BrowserFailure("browser_sensitive_field",
                        BrowserFormSafety.refusal(BrowserFormField(name = field, type = "password"))
                            ?: "Rivet will not type into this field.")
                }
                if (error == "not_found") {
                    throw BrowserFailure("browser_target", "Rivet couldn't find that field.")
                }
                val after = currentPageInfo()
                valueResult(call, buildJsonObject {
                    put("result", clean)
                    put("url", after.first)
                    put("changed", changeLine(beforeUrl, beforeTitle, after.first, after.second))
                }, "Typed into page field")
            }
        }
    }

    private suspend fun prepareKey(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val spec = try { BrowserKeyMapping.parse(args.str("key"), args.strList("modifiers")) }
            catch (e: IllegalArgumentException) { throw BrowserFailure("invalid_arguments", e.message ?: "Unknown key.") }
        val selector = args.str("selector").takeIf { it.isNotBlank() }
        val action = when (args.str("action").ifBlank { "press" }) {
            "press" -> "press"; "down" -> "down"; "up" -> "up"
            else -> throw BrowserFailure("invalid_arguments", "action must be press, down, or up.")
        }
        val hold = args.int("hold_ms") ?: 50
        if (hold !in 0..2_000) throw BrowserFailure("invalid_arguments", "hold_ms must be 0..2000.")
        rejectCaptchaPage()
        val target = if (selector != null) inspectControl(selector, null, null, null) else null
        if (target?.optBoolean("sensitive") == true) {
            return failedTool(call, "browser_sensitive_field",
                "Rivet will not send keys to a password, one-time-code, or payment field. Use the page in your browser and type it yourself.")
        }
        val riskyEnter = spec.key in setOf("Enter", " ") && target?.optBoolean("risky") == true
        val approval = if (riskyEnter) AgentApprovalRequest(call, "Approve page action",
            "Press ${spec.key} on \"${target?.optString("description")?.take(120).orEmpty()}\". It looks like a submit, send, publish, pay, or delete control.") else null
        return PreparedAgentTool(call, approval,
            effect = if (approval != null) AgentToolEffect.BrowserAction else AgentToolEffect.ReadOnly,
            replay = ActionReplay.SingleAttempt) {
            safe(call) {
                rejectCaptchaPage()
                val before = cachedPageInfo() ?: currentPageInfo()
                val (beforeUrl, beforeTitle) = before
                pacer.beforeAction()
                markActionDispatched()
                callLink("key", org.json.JSONObject()
                    .put("key_code", spec.keyCode).put("meta_state", spec.metaState)
                    .put("action", action).put("hold_ms", hold)
                    .apply { if (selector != null) put("selector", selector) })
                val after = currentPageInfo()
                valueResult(call, buildJsonObject {
                    put("key", spec.key)
                    put("modifiers", JsonArray(spec.modifiers.map { JsonPrimitive(it.name.lowercase()) }))
                    put("action", action)
                    put("dispatched", true)
                    put("url", after.first)
                    put("changed", changeLine(beforeUrl, beforeTitle, after.first, after.second))
                }, "Pressed ${spec.key}")
            }
        }
    }

    private suspend fun prepareScroll(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val direction = args.str("direction").ifBlank { "down" }
        val amount = args.int("amount") ?: 1
        if (direction.lowercase() !in setOf("up", "down")) throw BrowserFailure("invalid_arguments", "direction must be up or down.")
        if (amount !in 1..5) throw BrowserFailure("invalid_arguments", "amount must be 1..5.")
        return readOnly(call, ActionReplay.SingleAttempt) {
            rejectCaptchaPage()
            val before = cachedPageInfo() ?: currentPageInfo()
            val (beforeUrl, beforeTitle) = before
            pacer.beforeAction()
            markActionDispatched()
            val raw = runScript(BrowserDomScripts.scroll(direction, amount))
            val after = currentPageInfo()
            valueResult(call, buildJsonObject {
                put("result", raw)
                put("url", after.first)
                put("changed", changeLine(beforeUrl, beforeTitle, after.first, after.second))
            }, "Scrolled page")
        }
    }

    private suspend fun back(call: AgentToolCall): AgentToolResult {
        rejectCaptchaPage()
        val before = cachedPageInfo() ?: currentPageInfo()
        val (beforeUrl, beforeTitle) = before
        pacer.beforeAction()
        markActionDispatched()
        val body = callLink("back", org.json.JSONObject(), 20_000)
        return valueResult(call, buildJsonObject {
            put("url", body.optString("url"))
            put("changed", changeLine(beforeUrl, beforeTitle, body.optString("url"), body.optString("title")))
        }, "Went back")
    }

    private suspend fun prepareSwipe(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val x1 = args.int("x1") ?: 500
        val y1 = args.int("y1") ?: 800
        val x2 = args.int("x2") ?: 500
        val y2 = args.int("y2") ?: 200
        if (listOf(x1, y1, x2, y2).any { it !in 0..1000 }) {
            throw BrowserFailure("invalid_arguments", "browser_swipe coordinates are 0..1000.")
        }
        return readOnly(call, ActionReplay.SingleAttempt) {
            rejectCaptchaPage()
            val before = cachedPageInfo() ?: currentPageInfo()
            val (beforeUrl, beforeTitle) = before
            pacer.beforeAction()
            markActionDispatched()
            callLink("swipe", org.json.JSONObject()
                .put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2))
            val after = currentPageInfo()
            valueResult(call, buildJsonObject {
                put("result", "{\"swiped\":true}")
                put("url", after.first)
                put("changed", changeLine(beforeUrl, beforeTitle, after.first, after.second))
            }, "Swiped page")
        }
    }

    private suspend fun eval(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val expression = args.str("expression")
        if (expression.isBlank()) throw BrowserFailure("invalid_arguments", "browser_eval needs a non-empty expression.")
        if (expression.length > BrowserEvalPolicy.MAX_EXPRESSION_CHARS) {
            throw BrowserFailure("invalid_arguments",
                "expression is ${expression.length} chars; the limit is ${BrowserEvalPolicy.MAX_EXPRESSION_CHARS}.")
        }
        val timeout = args.int("timeout_ms") ?: 2_000
        if (timeout !in 100..5_000) throw BrowserFailure("invalid_arguments", "timeout_ms must be 100..5000.")
        val expected = args.str("expected_origin").takeIf { it.isNotBlank() }
        rejectCaptchaPage()
        pacer.beforeAction()
        val wrapped = BrowserEvalPolicy.wrapScript(expression)
        val result = runScript(wrapped, timeout.toLong() + 12_000, mainWorld = true)
        val payload = runCatching { org.json.JSONObject(result) }.getOrElse {
            throw BrowserFailure("browser_eval_exception",
                "The page returned an unreadable JS result. Retry with a simpler expression.")
        }
        val origin = BrowserEvalPolicy.originOf(currentPageInfo().first).orEmpty()
        if (expected != null && !BrowserEvalPolicy.sameOrigin(origin, expected)) {
            return failure(call, "browser_origin_mismatch",
                "Current page origin $origin does not match expected_origin $expected.",
                extra = { put("origin", origin) })
        }
        if (!payload.optBoolean("ok", false)) {
            return failure(call, "browser_eval_exception", payload.optString("message", "The JS expression failed.")) {
                put("origin", origin)
                put("name", payload.optString("name", "Error"))
            }
        }
        return valueResult(call, buildJsonObject {
            put("ok", true)
            put("origin", origin)
            put("type", payload.optString("type", "undefined"))
            put("value", payload.optString("value"))
            put("truncated", payload.optBoolean("truncated", false))
        }, "Evaluated browser JS")
    }

    private suspend fun waitFor(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val selector = args.str("selector").takeIf { it.isNotBlank() }
        val text = args.str("text").takeIf { it.isNotBlank() }
        val url = args.str("url").takeIf { it.isNotBlank() }
        val gone = args.bool("gone")
        val networkIdle = args.bool("network_idle")
        val js = args.str("js").takeIf { it.isNotBlank() }
        if (selector == null && text == null && url == null && !networkIdle && js == null) {
            throw BrowserFailure("invalid_arguments", "browser_wait_for needs at least one condition.")
        }
        val timeout = args.int("timeout_ms") ?: BrowserWaitLimits.DEFAULT_MS
        val poll = args.int("poll_ms") ?: BrowserWaitLimits.DEFAULT_POLL_MS
        if (timeout !in BrowserWaitLimits.MIN_MS..BrowserWaitLimits.MAX_MS) {
            throw BrowserFailure("invalid_arguments", "timeout_ms must be ${BrowserWaitLimits.MIN_MS}..${BrowserWaitLimits.MAX_MS}.")
        }
        if (poll !in 50..1_000) throw BrowserFailure("invalid_arguments", "poll_ms must be 50..1000.")
        val condition = listOfNotNull(
            selector?.let { "selector" }, text?.let { "text" }, url?.let { "url" },
            if (networkIdle) "network_idle" else null, js?.let { "js" }).joinToString(", ")
        val probe = BrowserDomScripts.waitProbe(selector, text, url, gone, networkIdle, js)
        val started = System.currentTimeMillis()
        while (true) {
            requireCurrentAction()
            val raw = runScript(probe, 15_000)
            val probeResult = runCatching { org.json.JSONObject(raw) }.getOrNull()
            if (probeResult?.optBoolean("ok") == true) {
                val info = currentPageInfo()
                return valueResult(call, buildJsonObject {
                    put("matched", true); put("timed_out", false)
                    put("elapsed_ms", (System.currentTimeMillis() - started).toInt())
                    put("url", info.first); put("title", info.second); put("condition", condition)
                }, "Browser condition matched")
            }
            val elapsed = System.currentTimeMillis() - started
            if (elapsed >= timeout) {
                val info = currentPageInfo()
                return failure(call, "browser_wait_timeout", "The condition was not met within ${timeout}ms.") {
                    put("matched", false); put("timed_out", true)
                    put("elapsed_ms", elapsed.toInt())
                    put("url", info.first); put("title", info.second); put("condition", condition)
                }
            }
            delay(poll.toLong().coerceAtMost((timeout - elapsed).coerceAtLeast(10L)))
        }
    }

    private suspend fun console(call: AgentToolCall, args: JsonObject): AgentToolResult {
        val level = args.str("level").ifBlank { "all" }
        if (level !in setOf("all", "error", "warn", "log")) throw BrowserFailure("invalid_arguments", "level must be all, error, warn, or log.")
        val sinceId = (args.int("since_id") ?: 0).coerceAtLeast(0)
        val limit = args.int("limit") ?: 50
        if (limit !in 1..100) throw BrowserFailure("invalid_arguments", "limit must be 1..100.")
        val raw = runScript(BrowserDomScripts.console(level, sinceId, limit, args.bool("clear")))
        val body = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: org.json.JSONObject()
        val entries = body.optJSONArray("entries") ?: org.json.JSONArray()
        val shaderRow = body.optJSONObject("shader")
        val shader = shaderRow?.let {
            BrowserShaderDiagnostics(
                firstError = it.optString("first_error").takeIf { value -> value.isNotBlank() },
                errors = it.optJSONArray("errors")?.let { rows ->
                    (0 until rows.length()).mapNotNull { index ->
                        rows.optString(index).takeIf { value -> value.isNotBlank() }
                    }
                }.orEmpty(),
                compileErrors = it.optInt("compile_errors", 0),
                linkErrors = it.optInt("link_errors", 0),
                webglErrorCount = it.optInt("webgl_error_count", 0),
                contextLost = it.optBoolean("context_lost", false),
            )
        }
        return valueResult(call, buildJsonObject {
            put("url", currentPageInfo().first)
            put("renderer_alive", true)
            put("total_buffered", body.optInt("totalBuffered", 0))
            put("error_count", body.optInt("errorCount", 0))
            put("next_since_id", body.optInt("nextSinceId", sinceId))
            put("truncated", body.optBoolean("truncated", false))
            shader?.let {
                put("shader_diagnostics", shaderJson(it))
                it.firstError?.let { error -> put("first_shader_error", error) }
            }
            put("entries", JsonArray((0 until entries.length()).map { i ->
                val row = entries.optJSONObject(i) ?: org.json.JSONObject()
                buildJsonObject {
                    put("id", row.optInt("id"))
                    put("level", row.optString("level"))
                    put("message", row.optString("message"))
                    put("source", row.optString("source"))
                    put("line", row.optInt("line"))
                }
            }))
        }, "Read browser console")
    }

    private suspend fun shot(call: AgentToolCall, args: JsonObject,
                             visionSupport: () -> VisionSupport): AgentToolResult {
        val frames = if ("frames" in args) {
            args.int("frames") ?: throw BrowserFailure("invalid_arguments", "frames must be an integer 0..120.")
        } else 0
        if (frames !in 0..120) {
            throw BrowserFailure("invalid_arguments", "frames must be an integer 0..120.")
        }
        val savePath = args.str("save_path").takeIf { it.isNotBlank() }?.let { raw ->
            val normalized = try {
                com.kaiser.rivet.agent.presentablePath(raw).value
            } catch (_: Exception) {
                throw BrowserFailure("invalid_arguments", "save_path must be a project-relative file path.")
            }
            val lower = normalized.lowercase()
            if (!lower.endsWith(".png") && !lower.endsWith(".webp")) {
                throw BrowserFailure("invalid_arguments", "save_path must end in .png or .webp.")
            }
            if (saveShot == null) {
                throw BrowserFailure("browser_save_unavailable", "Open a project to save browser captures.")
            }
            normalized
        }
        var framesRendered = frames
        var frozen = false
        if (frames > 0) {
            val stepped = stepFirefoxFrames(frames)
            framesRendered = stepped.first
            frozen = !stepped.second
        }
        val probe = runCatching {
            runScript(BrowserDomScripts.probe, 5_000)
        }.getOrNull()?.let(BrowserPageProbeParser::parse)
        if (probe?.frozenNow() == true) frozen = true
        val canvasCapture = captureFirefoxCanvases()
        val body = callLink("shot", org.json.JSONObject(), 20_000)
        val rawBytes = runCatching { Base64.decode(body.optString("data"), Base64.NO_WRAP) }.getOrNull()
            ?: throw BrowserFailure("browser_shot_failed", "Firefox returned an invalid screenshot.")
        val savePng = savePath?.lowercase()?.endsWith(".png") == true
        val composite = if (canvasCapture != null) {
            runCatching {
                val source = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return@runCatching null
                val mutable = source.copy(Bitmap.Config.ARGB_8888, true) ?: return@runCatching null
                if (mutable !== source) source.recycle()
                val result = BrowserCanvasComposer.composite(mutable, canvasCapture,
                    probe?.cssWidth ?: 0, probe?.cssHeight ?: 0)
                val output = ByteArrayOutputStream()
                if (savePng) mutable.compress(Bitmap.CompressFormat.PNG, 100, output)
                else mutable.compress(Bitmap.CompressFormat.WEBP, 78, output)
                val encoded = output.toByteArray()
                mutable.recycle()
                encoded to result
            }.getOrNull()
        } else null
        val bytes = composite?.first?.takeIf { it.isNotEmpty() } ?: rawBytes
        val store = BrowserShotStore(context.filesDir, projectKey)
        val file = if (savePng) store.newShot(extension = "png") else store.newShot()
        withContext(Dispatchers.IO) { file.writeBytes(bytes) }
        val projectPath = savePath?.let { target ->
            val projectBytes = if (target.lowercase().endsWith(".png") && !savePng) {
                runCatching {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
                    val output = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                    bitmap.recycle()
                    output.toByteArray()
                }.getOrNull() ?: bytes
            } else bytes
            saveShot?.invoke(target, projectBytes)
                ?: throw BrowserFailure("browser_save_unavailable", "Open a project to save browser captures.")
        }
        val attachment = VisionCapability.shotAttachment(visionSupport(), file.absolutePath)
        val dpr = probe?.devicePixelRatio?.takeIf { it > 0.0 } ?: 0.0
        val cssW = probe?.cssWidth?.takeIf { it > 0 } ?: 0
        val cssH = probe?.cssHeight?.takeIf { it > 0 } ?: 0
        val vw = if (dpr > 0.0 && cssW > 0) (cssW * dpr).toInt() else body.optInt("width", 0)
        val vh = if (dpr > 0.0 && cssH > 0) (cssH * dpr).toInt() else body.optInt("height", 0)
        return valueResult(call, buildJsonObject {
            put("path", file.absolutePath)
            put("mime", if (savePng) "image/png" else "image/webp")
            put("width", body.optInt("width", 0))
            put("height", body.optInt("height", 0))
            put("device_pixel_ratio", dpr)
            put("css_width", cssW)
            put("css_height", cssH)
            put("viewport", buildJsonObject {
                put("width", vw); put("height", vh)
                put("css_width", cssW); put("css_height", cssH)
                put("device_pixel_ratio", dpr)
            })
            put("canvas_count", canvasCapture?.layers?.size ?: 0)
            put("canvases_captured", composite?.second?.captured ?: 0)
            composite?.second?.warning?.let { put("canvas_warning", it) }
            put("frozen", frozen)
            if (frames > 0) {
                put("frames_requested", frames)
                put("frames_rendered", framesRendered)
            }
            projectPath?.let { put("project_path", it); put("project_mime", if (savePng) "image/png" else "image/webp") }
            put("vision_attached", attachment.attached)
            attachment.note?.let { put("vision_note", it) }
        }, "Captured browser viewport", attachment.imagePath, attachment.imageMime)
    }

    private suspend fun stepFirefoxFrames(frames: Int): Pair<Int, Boolean> {
        runCatching { runScript(BrowserDomScripts.stepFrames(frames), 10_000) }
        val timeout = minOf(4_000L, frames * 250L + 500L)
        val started = System.currentTimeMillis()
        var completed = 0
        while (true) {
            val raw = runCatching { runScript(BrowserDomScripts.stepState, 5_000) }.getOrNull()
            val parsed = raw?.let(BrowserFrameStepParser::parse)
            if (parsed != null) {
                completed = parsed.first.coerceIn(0, frames)
                if (parsed.second || completed >= frames) return completed to true
            }
            if (System.currentTimeMillis() - started >= timeout) return completed to false
            delay(16L)
        }
    }

    private suspend fun captureFirefoxCanvases(): BrowserCanvasCapture? {
        val firstRaw = runCatching { runScript(BrowserDomScripts.canvasCapture(), 10_000) }.getOrNull()
            ?: return null
        val firstClean = BrowserElementRefs.unwrapJsResult(firstRaw)
        if (firstClean != "scheduled") return BrowserCanvasCaptureParser.parse(firstClean)
        val deadline = System.currentTimeMillis() + 900L
        while (System.currentTimeMillis() < deadline) {
            delay(16L)
            val raw = runCatching { runScript(BrowserDomScripts.canvasPoll, 5_000) }.getOrNull() ?: continue
            val clean = BrowserElementRefs.unwrapJsResult(raw)
            if (clean.isNotEmpty() && clean != "null") {
                BrowserCanvasCaptureParser.parse(clean)?.let { return it }
            }
        }
        val direct = runCatching { runScript(BrowserDomScripts.canvasDirect(), 10_000) }.getOrNull()
            ?: return null
        return BrowserCanvasCaptureParser.parse(direct)
    }

    private suspend fun close(call: AgentToolCall): AgentToolResult {
        callLink("close", org.json.JSONObject())
        return valueResult(call, buildJsonObject { put("closed", true) }, "Closed visual browser")
    }

    private fun prepareReset(call: AgentToolCall, args: JsonObject): PreparedAgentTool {
        val clear = args.bool("clear_storage")
        val reopen = (args["reopen"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
        val approval = if (clear) AgentApprovalRequest(call, "Clear browser data?",
            "This clears site data and cookies in Firefox and may sign you out.") else null
        return PreparedAgentTool(call, approval,
            effect = if (clear) AgentToolEffect.BrowserAction else AgentToolEffect.ReadOnly,
            replay = ActionReplay.SingleAttempt) {
            safe(call) {
                rejectCaptchaPage()
                pacer.beforeAction()
                markActionDispatched()
                val body = callLink("reset", org.json.JSONObject()
                    .put("reopen", reopen).put("clear_storage", clear), 30_000)
                valueResult(call, buildJsonObject {
                    put("reset", true)
                    put("renderer_killed", false)
                    put("storage_cleared", clear)
                    put("reopened", reopen)
                    put("url", body.optString("url"))
                    put("title", body.optString("title"))
                    put("viewport", body.optJSONObject("viewport")?.let { vp ->
                        buildJsonObject { put("width", vp.optInt("width")); put("height", vp.optInt("height")) }
                    } ?: buildJsonObject { put("width", 0); put("height", 0) })
                    put("tier", "normal")
                    put("alive", body.optBoolean("alive", true))
                }, if (reopen) "Reset and reopened browser" else "Reset browser")
            }
        }
    }

    private fun changeLine(beforeUrl: String, beforeTitle: String,
                           url: String = beforeUrl, title: String = beforeTitle): String {
        val u = if (url != beforeUrl) "URL $url" else "URL unchanged"
        val t = if (title != beforeTitle && title.isNotBlank()) "title $title" else ""
        return listOf(u, t).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun failedTool(call: AgentToolCall, code: String, message: String) =
        PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly) { failure(call, code, message) }

    private fun stoppedResult(call: AgentToolCall, message: String) = AgentToolResult(
        call.id, call.name,
        buildJsonObject { put("state", "browser_stopped"); put("detail", message) }.toString(),
        error = false, summary = "Stopped  ${call.name}",
    )

    private fun failure(call: AgentToolCall, code: String, message: String,
                        extra: JsonObjectBuilder.() -> Unit = {}): AgentToolResult {
        val (url, title) = if (code.startsWith("browser_firefox_") || code == "browser_tool_timeout" || code == "browser_firefox_not_paired") "" to "" else cachedStatus()
        return AgentToolResult(call.id, call.name, buildJsonObject {
            put("error", code)
            put("detail", message)
            put("url", url)
            put("title", title)
            val action = AgentToolError.action(code)
                ?: "Check browser_status before retrying; do not repeat a submit blindly."
            put("required_action", action)
            extra()
        }.toString(), true, "Failed  ${call.name}")
    }

    private fun cachedStatus(): Pair<String, String> {
        val cached = link.snapshot()
        return (cached?.optString("url").orEmpty()) to (cached?.optString("title").orEmpty())
    }

    private fun valueResult(call: AgentToolCall, value: JsonObject, summary: String,
                            imagePath: String? = null, imageMime: String? = null) =
        AgentToolResult(call.id, call.name, value.toString(),
            summary = summary, imagePath = imagePath, imageMime = imageMime)

    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
    private fun JsonObject.str(key: String): String = primitive(key)?.content.orEmpty()
    private fun JsonObject.bool(key: String): Boolean = boolOrNull(key) == true
    private fun JsonObject.boolOrNull(key: String): Boolean? = primitive(key)?.content?.toBooleanStrictOrNull()
    private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull
    private fun JsonObject.strList(key: String): List<String> {
        val arr = this[key] as? JsonArray ?: return emptyList()
        return arr.map { it.jsonPrimitive.content }
    }


    private fun probeOf(body: org.json.JSONObject?): BrowserPageProbe? {
        val raw = body?.optJSONObject("page_probe")?.toString()
            ?: body?.optString("page_probe")?.takeIf { it.isNotBlank() }
            ?: return null
        return BrowserPageProbeParser.parse(raw)
    }

    private fun shaderJson(shader: BrowserShaderDiagnostics) = buildJsonObject {
        put("first_error", shader.firstError?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
        put("compile_errors", shader.compileErrors)
        put("link_errors", shader.linkErrors)
        put("webgl_error_count", shader.webglErrorCount)
        put("context_lost", shader.contextLost)
        put("errors", JsonArray(shader.errors.map { JsonPrimitive(it) }))
    }

}

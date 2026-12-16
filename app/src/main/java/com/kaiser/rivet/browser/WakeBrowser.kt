package com.kaiser.rivet.browser

import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// One wake owns one text document. It never attaches to the user's WebView or its cookies.
internal class WakeBrowser(
    private val router: BrowserBackendRouter,
    private val reader: ReaderService = WakeReader.service,
) {
    private val ticket = router.current.value
    private var page: ReaderDocument? = null

    fun prepare(call: AgentToolCall): PreparedAgentTool? {
        if (call.name !in BrowserTools.NAMES) return null
        val replay = if (call.name == "browser_open") ActionReplay.SingleAttempt else ActionReplay.ReadOnly
        return PreparedAgentTool(call, null, effect = AgentToolEffect.ReadOnly, replay = replay) {
            try {
                requireCurrentAction()
                router.enter(ticket)
                try {
                    val args = com.kaiser.rivet.provider.parseJsonObject(call.arguments)
                        ?: throw BrowserFailure("invalid_arguments")
                    val content = execute(call.name, args)
                    AgentToolResult(call.id, call.name, content.toString(), summary = "Browser reader")
                } finally {
                    router.leave()
                }
            } catch (error: BrowserFailure) {
                AgentToolResult(call.id, call.name, AgentToolError.content(error.code), error = true,
                    summary = AgentToolError.action(error.code) ?: "Browser read failed")
            }
        }
    }

    private suspend fun execute(name: String, args: JsonObject): JsonObject {
        fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw BrowserFailure("invalid_arguments")
        fun number(key: String) = (args[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            ?: throw BrowserFailure("invalid_arguments")
        val document = page
        return when (name) {
            "browser_status" -> buildJsonObject {
                put("mode", "reader")
                put("page_ready", document != null)
                put("url", document?.url.orEmpty())
                put("title", document?.title.orEmpty())
                put("visual", false)
            }
            "browser_close" -> {
                page = null
                buildJsonObject { put("closed", true) }
            }
            "browser_open" -> {
                page = null
                if ("preview_entry" in args || "preview_root" in args ||
                    args["new_tab"] == JsonPrimitive(true) || args["new_window"] == JsonPrimitive(true) ||
                    ("mode" in args && string("mode") !in setOf("reader", "auto"))) foreground()
                val url = BrowserUrlPolicy.normalize(string("url"))
                if (!WakeReader.allowed(url)) foreground()
                requireCurrentAction()
                markActionDispatched()
                val loaded = reader.fetchForWake(url)
                requireCurrentAction()
                val next = loaded.document
                if (next.text.isBlank() || next.needsRenderer) foreground()
                page = next
                buildJsonObject {
                    put("url", next.url)
                    put("title", next.title)
                    put("chunks", next.chunks.size)
                    put("mode", "reader")
                    put("visual", false)
                    put("http_status", loaded.httpStatus)
                    put("text", next.chunks.first().text)
                    put("chunk", 0)
                    put("is_last", next.chunks.size == 1)
                }
            }
            "browser_read" -> {
                if (document == null) throw BrowserFailure("browser_not_open")
                val index = when {
                    "offset" in args -> ReaderExtractor.chunkIndexForOffset(document.text.length, number("offset"))
                    "chunk" in args -> number("chunk")
                    else -> 0
                }
                val chunk = document.chunks.getOrNull(index) ?: throw BrowserFailure("browser_chunk_out_of_range")
                buildJsonObject {
                    put("url", document.url)
                    put("title", document.title)
                    put("chunk", index)
                    put("total", chunk.total)
                    put("anchor", chunk.anchor)
                    put("text", chunk.text)
                    put("is_last", index == chunk.total - 1)
                    put("refs", JsonArray(emptyList()))
                }
            }
            "browser_find" -> {
                if (document == null) throw BrowserFailure("browser_not_open")
                val query = string("text").takeIf { it.isNotBlank() } ?: throw BrowserFailure("invalid_arguments")
                buildJsonObject {
                    put("query", query)
                    put("hits", JsonArray(ReaderExtractor.find(document.text, query).map { hit ->
                        buildJsonObject { put("snippet", hit.snippet); put("offset", hit.offset) }
                    }))
                }
            }
            else -> foreground()
        }
    }

    private fun foreground(): Nothing = throw BrowserFailure("browser_foreground_required")

    companion object {
        val definitions = BrowserTools.definitions.mapNotNull { tool ->
            val text = when (tool.name) {
                "browser_open" -> "Open a public HTTPS text page without cookies or sign-in. " +
                    "Use mode reader. Interactive or private pages require the foreground."
                "browser_read" -> "Read a chunk of the public document opened in this wake."
                "browser_find" -> "Find text in the public document opened in this wake."
                "browser_status" -> "Check this wake's text reader; it has no access to live tabs."
                "browser_close" -> "Close this wake's text document."
                else -> return@mapNotNull null
            }
            if (tool.name != "browser_open") tool.copy(description = text)
            else tool.copy(description = text, parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("url", buildJsonObject { put("type", "string") })
                    put("mode", buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(listOf(JsonPrimitive("reader"), JsonPrimitive("auto"))))
                    })
                })
                put("required", JsonArray(listOf(JsonPrimitive("url"))))
                put("additionalProperties", false)
            })
        }
    }
}

package com.kaiser.rivet.browser

import android.content.Context
import com.kaiser.rivet.agent.AgentApprovalRequest
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.BasicAutonomyRisk
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.requireCurrentAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

internal class BrowserUploadTool(private val app: Context, private val source: BrowserUploadSource, private val runId: String) {
    suspend fun prepare(call: AgentToolCall, args: JsonObject, session: BrowserSession): PreparedAgentTool {
        val selector = (args["selector"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val paths = (args["paths"] as? JsonArray)?.map {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: invalidArguments()
        } ?: invalidArguments()
        if (args.size != 2 || selector.isBlank() || selector.length > 1024 || !plainUploadLabel(selector) ||
            paths.size !in 1..8 || paths.distinct().size != paths.size) invalidArguments()
        val target = session.uploadTarget(runId)
        var remaining = MAX_BROWSER_UPLOAD_BYTES
        val reviewed = paths.map { path ->
            source.read(path, null, remaining).also { remaining -= it.size }
        }
        val detail = buildString {
            append("Offer to ${target.origin}, input ${JsonPrimitive(selector)}:")
            reviewed.forEach { append("\n${JsonPrimitive(it.path)} (${it.size} bytes, ${it.mime})") }
        }
        return PreparedAgentTool(call, AgentApprovalRequest(call, "Upload these files?", detail),
            effect = AgentToolEffect.BrowserAction, basicAutonomyRisk = BasicAutonomyRisk.Elevated,
            requiresNativeConsent = true, validateTarget = { session.uploadTargetStillSelected(target) }) {
            requireCurrentAction()
            val store = BrowserUploadStore.get(app)
            val batch = store.reserve(reviewed)
            try {
                withContext(Dispatchers.IO) {
                    store.prepareDirectory()
                    for ((record, approved) in batch.records.zip(reviewed)) {
                        requireCurrentAction()
                        val current = try {
                            record.file.outputStream().use { source.read(approved.path, it, approved.size) }
                        } catch (e: BrowserFailure) {
                            if (e.code == "browser_upload_limit") changed()
                            throw e
                        }
                        if (current != approved) changed()
                    }
                }
                val delivered = session.upload(target, selector, batch.records.map { it.upload }) { store.retain(batch) }
                val result = buildJsonObject {
                    put("delivery", "chooser")
                    put("origin", target.origin)
                    put("files", JsonArray(delivered.map { buildJsonObject {
                        put("name", it.name); put("size", it.size); put("mime", it.mimeType)
                    } }))
                    put("next", "Read the page to verify it accepted the files.")
                }
                AgentToolResult(call.id, call.name, result.toString(), summary = "Offered ${delivered.size} file(s) to ${target.origin}")
            } catch (_: IOException) {
                throw BrowserFailure("browser_upload_stage", "Rivet could not stage the upload in its private cache.")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { store.finish(batch) }
            }
        }
    }

    private fun changed(): Nothing = throw BrowserFailure("browser_upload_changed",
        "An upload file changed after review. Nothing was offered. Start a new upload.")
    private fun invalidArguments(): Nothing = throw BrowserFailure("invalid_arguments",
        "Use a file-input selector and 1 to 8 distinct workspace or inbox paths.")

}

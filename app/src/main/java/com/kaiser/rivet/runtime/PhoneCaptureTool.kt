package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.ActionNoLongerAuthorized
import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.AgentFileSnapshot
import com.kaiser.rivet.agent.PresentedFile
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentToolError
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.agent.markActionDispatched
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.provider.VisionSupport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

internal object PhoneCaptureTool {
    fun prepare(
        call: AgentToolCall,
        vision: () -> VisionSupport,
        saveToProject: (suspend (String) -> AgentFileSnapshot)? = null,
        capture: suspend () -> PhoneCaptureResult,
    ) = PreparedAgentTool(call, null, replay = ActionReplay.SingleAttempt) {
        val args = runCatching { Json.parseToJsonElement(call.arguments) }.getOrNull()
        if (args != buildJsonObject {}) return@PreparedAgentTool failure(call, "invalid_arguments")
        if (saveToProject == null) return@PreparedAgentTool failure(call, "phone_shot_needs_project")
        // Android still owns the fresh consent dialogue; this gate is not second consent.
        requireCurrentAction()
        markActionDispatched() // Android consent/capture was requested, not guaranteed completed.
        val result = capture()
        val path = result.path ?: return@PreparedAgentTool failure(call, result.error ?: "phone_shot_unavailable",
            result.stage ?: "capture")
        val saved = try {
            projectDeadline(30_000) {
                requireCurrentAction()
                saveToProject(path)
            }
        } catch (_: ActionNoLongerAuthorized) {
            discardUnattachedCapture(path)
            return@PreparedAgentTool stoppedAfterCapture(call, saved = false)
        } catch (e: CancellationException) {
            discardUnattachedCapture(path)
            throw e
        } catch (_: Exception) {
            discardUnattachedCapture(path)
            return@PreparedAgentTool failure(call, "phone_shot_save_failed", "project_save")
        }
        try {
            // Saving and attaching to a provider request are distinct boundaries.
            requireCurrentAction()
        } catch (_: ActionNoLongerAuthorized) {
            discardUnattachedCapture(path)
            return@PreparedAgentTool stoppedAfterCapture(call, saved = true)
        } catch (e: CancellationException) {
            discardUnattachedCapture(path)
            throw e
        }
        val attachment = VisionCapability.shotAttachment(vision(), path)
        val screen = if (result.rivetVisible) "Rivet's own screen" else "the phone screen"
        val label = "Captured $screen. The screenshot is saved in the project and shown to the user in chat."
        val content = buildJsonObject {
            put("path", saved.path)
            put("mime", "image/png")
            put("width", result.width)
            put("height", result.height)
            put("description", label)
            put("vision_attached", attachment.attached)
            if (!attachment.attached) put("vision_note", "The model can't view it, but the user can see it in chat.")
        }
        AgentToolResult(call.id, call.name, content.toString(), summary = label,
            imagePath = attachment.imagePath, imageMime = if (attachment.attached) "image/png" else null,
            presentedFiles = listOf(PresentedFile(saved.path, "Phone screenshot", saved.sha256)))
    }

    private fun stoppedAfterCapture(call: AgentToolCall, saved: Boolean): AgentToolResult {
        val detail = if (saved) "The captured image was saved before permission changed; it was not attached."
        else "Android captured the screen, but permission changed; Rivet did not save or attach it."
        return AgentToolResult(call.id, call.name, buildJsonObject {
            put("error", "phone_shot_permission_changed")
            put("stage", if (saved) "attachment" else "project_save")
            put("captured", true)
            put("saved", saved)
            put("vision_attached", false)
            put("detail", detail)
        }.toString(), error = true, summary = detail)
    }

    // The capture callback only yields a private, app-created phone-shots UUID; this is
    // never a project file or a tool-supplied path. Delete only that unattached temp image.
    private val ownedCaptureName = Regex("""[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\.png""")
    private fun discardUnattachedCapture(path: String) {
        val file = File(path)
        if (file.isAbsolute && file.parentFile?.name == "phone-shots" && ownedCaptureName.matches(file.name)) {
            runCatching { file.delete() }
        }
    }

    private fun failure(call: AgentToolCall, code: String, stage: String = "request") =
        AgentToolResult(call.id, call.name, buildJsonObject {
            Json.parseToJsonElement(AgentToolError.content(code)).jsonObject.forEach { (key, value) -> put(key, value) }
            put("stage", stage)
        }.toString(), error = true,
            summary = AgentToolError.action(code) ?: "Screen capture failed.")

    val definition = AgentToolDefinition(
        "phone_shot",
        "Request one phone screenshot. Rivet must be open. Android asks for consent every time and Rivet captures after consent. The screenshot is saved in the project and shown in chat even if the model can't view it.",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
            put("additionalProperties", false)
        },
    )
}

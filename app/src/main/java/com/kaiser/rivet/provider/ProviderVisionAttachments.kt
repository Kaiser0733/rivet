package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ProjectImageInput
import com.kaiser.rivet.agent.attachmentObservation
import com.kaiser.rivet.agent.evenlySpaced
import com.kaiser.rivet.agent.videoFramePaths
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Base64 travels only in the transient request body, never in AgentToolResult.content. */
data class EncodedImage(val mime: String, val base64: String)
internal data class ToolImage(val label: String, val image: EncodedImage)

internal object ProviderVisionAttachments {
    /**
     * Every durable screenshot/tool image stays in the row that first sent it. For a batch of
     * browser_shot results, only the last viewport is attached; earlier ones are consistently
     * projected as text-only so the wire stays byte-identical on later turns.
     */
    fun durableImageResults(messages: List<AgentMessage>): List<AgentToolResult> = buildList {
        for (message in messages) {
            if (message.role != AgentRole.Tool) continue
            val latestShot = message.toolResults.lastOrNull {
                it.name == "browser_shot" && !it.imagePath.isNullOrBlank()
            }
            for (result in message.toolResults) {
                if (result.imagePath.isNullOrBlank()) continue
                if (result.name == "browser_shot" && result !== latestShot) continue
                add(result)
            }
        }
    }

    /** Legacy helper used by callers that inspect only the active trailing tool row. */
    fun trailingImageResults(messages: List<AgentMessage>): List<AgentToolResult> {
        val index = BrowserShotDelivery.trailingToolIndex(messages)
        if (index < 0) return emptyList()
        return messages[index].toolResults.filter { !it.imagePath.isNullOrBlank() }
    }

    fun durableImages(
        messages: List<AgentMessage>,
        encode: ((String) -> EncodedImage?)? = null,
    ): Map<String, EncodedImage> = buildMap {
        for (result in durableImageResults(messages)) {
            val path = result.imagePath ?: continue
            if (result.name != "browser_shot") {
                (encode ?: ImageAttachmentEncoder::encodeForWire)(path)?.let { put(result.callId, it) }
                continue
            }
            val image = (encode ?: ImageAttachmentEncoder::encodeBrowserShot)(path)
            if (image != null && image.base64.length in 1..ImageAttachmentEncoder.SHOT_BASE64_LIMIT) {
                put(result.callId, image)
            }
        }
    }

    fun trailingImages(
        messages: List<AgentMessage>,
        encode: ((String) -> EncodedImage?)? = null,
    ): Map<String, EncodedImage> = buildMap {
        val latestShot = BrowserShotDelivery.latest(messages)
        for (result in trailingImageResults(messages)) {
            val path = result.imagePath ?: continue
            if (result.name != "browser_shot") {
                (encode ?: ImageAttachmentEncoder::encodeForWire)(path)?.let { put(result.callId, it) }
                continue
            }
            if (result !== latestShot) continue
            val image = (encode ?: ImageAttachmentEncoder::encodeBrowserShot)(path)
            if (image != null && image.base64.length in 1..ImageAttachmentEncoder.SHOT_BASE64_LIMIT) {
                put(result.callId, image)
            }
        }
    }

    fun prepare(
        messages: List<AgentMessage>,
        support: VisionSupport,
        videoFrameLimit: Int? = null,
        encode: ((String) -> EncodedImage?)? = null,
    ): Pair<List<AgentMessage>, Map<String, EncodedImage>> {
        val projectImages = projectImageInputs(messages)
        val frameKeys = projectFrameKeys(messages)
        val projectFrames = projectImages.keys.filter { it in frameKeys }
        val keptProjectFrames = videoFrameLimit?.let { evenlySpaced(projectFrames, it).toSet() }
        val selectedProject = if (keptProjectFrames == null) projectImages else
            projectImages.filterKeys { it !in frameKeys || it in keptProjectFrames }
        if (support is VisionSupport.Unsupported) {
            val prepared = messages.flatMap { message ->
                when {
                    message.role == AgentRole.Tool && projectImages.isNotEmpty() ->
                        listOf(withProjectImageStatus(message, projectImages, "This model cannot view project images."))
                    message.role == AgentRole.User && message.imagePaths.isNotEmpty() ->
                        withImageObservations(message, message.imagePaths, "This model cannot view images.", emptyList())
                    else -> listOf(message)
                }
            }
            return BrowserShotDelivery.projectAll(prepared, emptyMap()) to emptyMap()
        }
        val encodeFile = encode ?: ImageAttachmentEncoder::encodeForWire
        val projectEncoded = selectedProject.mapNotNull { (key, input) ->
            encodeFile(input.cachePath)?.let { key to it }
        }.toMap()
        val unavailable = selectedProject.filterKeys { it !in projectEncoded }
        val withProjectStatus = if (unavailable.isEmpty()) messages else messages.map { message ->
            if (message.role == AgentRole.Tool) {
                withProjectImageStatus(message, unavailable, "Rivet couldn't load these images for the model.")
            } else message
        }
        // Keep every durable attachment in the message that first sent it so later turns
        // extend the provider prefix instead of rewriting it.
        val userPaths = messages.asSequence()
            .filter { it.role == AgentRole.User }
            .flatMap { it.imagePaths.asSequence() }
            .distinct()
            .toList()
        val framePaths = videoFramePaths(messages)
        val userFrames = userPaths.filter { it in framePaths }
        val keptUserFrames = videoFrameLimit?.let { evenlySpaced(userFrames, it).toSet() }
        val selectedUserPaths = if (keptUserFrames == null) userPaths else
            userPaths.filter { it !in framePaths || it in keptUserFrames }
        val encoded = selectedUserPaths
            .mapNotNull { path -> encodeFile(path)?.let { path to it } }.toMap()
        val userImages = encoded.mapKeys { userKey(it.key) }
        val prepared = withProjectStatus.flatMap { message ->
            if (message.role != AgentRole.User || message.imagePaths.isEmpty()) listOf(message) else {
                val missing = message.imagePaths.filter { it in selectedUserPaths && it !in encoded }
                if (missing.isEmpty()) listOf(message) else withImageObservations(message, missing,
                    "Shared image no longer available.", message.imagePaths.filter { it in encoded })
            }
        }
        val allImages = durableImages(prepared, encode) + projectEncoded + userImages
        // When a provider image cap is known, keep the earliest attachments so later
        // turns append text-only rows and never rewrite an earlier attached row.
        val images = if (videoFrameLimit != null && allImages.size > videoFrameLimit) {
            allImages.entries.take(videoFrameLimit).associateTo(LinkedHashMap()) { it.key to it.value }
        } else allImages
        return BrowserShotDelivery.projectAll(prepared, images) to images
    }

    private fun videoFramePaths(messages: List<AgentMessage>): Set<String> = buildSet {
        for (message in messages) {
            if (message.role == AgentRole.User) addAll(message.videoFramePaths())
            if (message.role == AgentRole.Tool) message.toolResults.forEach { result ->
                result.videoFrames.forEach { add(it.path) }
            }
        }
    }

    private fun projectFrameKeys(messages: List<AgentMessage>): Set<String> = buildSet {
        messages.filter { it.role == AgentRole.Tool }.forEach { message ->
            message.toolResults.forEach { result ->
                result.videoFrames.forEach { add(projectKey(result, it)) }
            }
        }
    }

    private fun withImageObservations(
        message: AgentMessage, paths: List<String>, note: String, available: List<String>,
    ): List<AgentMessage> {
        val cleaned = message.copy(
            userImagePath = available.firstOrNull(),
            userImagePaths = available.drop(1),
        )
        if (paths.isEmpty()) return listOf(cleaned)
        val text = paths.joinToString("\n") {
            "Shared image: inbox/${it.substringAfterLast('/')}. $note"
        }
        return listOf(cleaned, attachmentObservation(text))
    }

    private fun userKey(path: String) = "\u0000shared-image:$path"

    fun userImages(message: AgentMessage, images: Map<String, EncodedImage>): List<EncodedImage> =
        message.imagePaths.mapNotNull { images[userKey(it)] }

    fun toolImages(
        result: AgentToolResult, images: Map<String, EncodedImage>, screenshotPrefix: String = "Screenshot from",
    ): List<ToolImage> = buildList {
        images[result.callId]?.let { add(ToolImage("[$screenshotPrefix ${result.name}]", it)) }
        (result.projectImages + result.videoFrames).forEach { input ->
            images[projectKey(result, input)]?.let { add(ToolImage("[Project image: ${input.path}]", it)) }
        }
    }

    private fun projectKey(result: AgentToolResult, input: ProjectImageInput): String =
        "\u0000project-image:${result.callId}:${input.path}"

    internal fun projectImageInputs(messages: List<AgentMessage>): Map<String, ProjectImageInput> = buildMap {
        for (message in messages) {
            if (message.role != AgentRole.Tool) continue
            for (result in message.toolResults) {
                result.projectImages.forEach { put(projectKey(result, it), it) }
                result.videoFrames.forEach { put(projectKey(result, it), it) }
            }
        }
    }

    private fun withProjectImageStatus(
        message: AgentMessage, unavailable: Map<String, ProjectImageInput>, note: String,
    ): AgentMessage = message.copy(toolResults = message.toolResults.map { result ->
        val missing = (result.projectImages + result.videoFrames).filter { projectKey(result, it) in unavailable }
        if (missing.isEmpty()) result else {
            val original = parseJsonObject(result.content) ?: JsonObject(mapOf("output" to JsonPrimitive(result.content)))
            val adjusted = if ("image_input" in original) original + ("image_input" to JsonPrimitive(note)) else original
            result.copy(content = JsonObject(adjusted + ("vision_note" to JsonPrimitive(
                "$note Files: ${missing.joinToString { it.path }}",
            ))).toString())
        }
    })

    fun hasTrailingImages(messages: List<AgentMessage>): Boolean =
        messages.lastOrNull()?.let { it.role == AgentRole.User && it.imagePaths.isNotEmpty() } == true ||
            trailingImageResults(messages).isNotEmpty() || projectImageInputs(messages).isNotEmpty()

    fun needsPreparation(messages: List<AgentMessage>) =
        messages.any { it.imagePaths.isNotEmpty() } ||
            messages.any { message ->
                message.role == AgentRole.Tool && message.toolResults.any { result ->
                    !result.imagePath.isNullOrBlank() || result.projectImages.isNotEmpty() || result.videoFrames.isNotEmpty()
                }
            }
}

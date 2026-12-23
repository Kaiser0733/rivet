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
     * Only the tool message at the very end of the active loop may hydrate images.
     * Older screenshots keep their JSON path so a cleaned shot file cannot break a turn.
     */
    fun trailingImageResults(messages: List<AgentMessage>): List<AgentToolResult> {
        val index = BrowserShotDelivery.trailingToolIndex(messages)
        if (index < 0) return emptyList()
        return messages[index].toolResults.filter { !it.imagePath.isNullOrBlank() }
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
        if (support != VisionSupport.Supported) {
            val prepared = messages.flatMap { message ->
                when {
                    message.role == AgentRole.Tool && projectImages.isNotEmpty() ->
                        listOf(withProjectImageStatus(message, projectImages, "This model cannot view project images."))
                    message.role == AgentRole.User && message.imagePaths.isNotEmpty() -> {
                        val note = if (support is VisionSupport.Unsupported) "This model cannot view images."
                            else "Rivet could not confirm that this model accepts images."
                        withImageObservations(message, message.imagePaths, note, emptyList())
                    }
                    else -> listOf(message)
                }
            }
            val images = if (support is VisionSupport.Unsupported) emptyMap() else trailingImages(messages, encode)
            return BrowserShotDelivery.project(prepared, images) to images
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
        val framePaths = videoFramePaths(messages)
        val historicPaths = historyVideoFrames(messages)
        val last = messages.lastOrNull()?.takeIf { it.role == AgentRole.User && it.imagePaths.isNotEmpty() }
        val latestImage = messages.asReversed().firstOrNull { message ->
            message.role == AgentRole.User && message.imagePaths.any { it !in framePaths }
        }
        val latestPaths = latestImage?.imagePaths.orEmpty().filter { it !in framePaths }
        val lastFrames = last?.imagePaths.orEmpty().filter { it in framePaths }
        val userPaths = (historicPaths + lastFrames + latestPaths).distinct()
        val userFrames = userPaths.filter { it in framePaths }
        val keptUserFrames = videoFrameLimit?.let { evenlySpaced(userFrames, it).toSet() }
        val selectedUserPaths = if (keptUserFrames == null) userPaths else
            userPaths.filter { it !in framePaths || it in keptUserFrames }
        val encoded = selectedUserPaths
            .mapNotNull { path -> encodeFile(path)?.let { path to it } }.toMap()
        val userImages = encoded.mapKeys { userKey(it.key) }
        val missing = latestPaths.filter { it in selectedUserPaths && it !in encoded }
        val detached = if (latestImage == null) emptyList() else messages.asSequence()
            .filter { it.role == AgentRole.User && it !== latestImage }
            .flatMap { it.imagePaths.asSequence() }
            .filter { it !in framePaths && it !in encoded }
            .distinct().toList()
        val notices = if (detached.isEmpty()) "" else
            "Earlier attached image(s) are no longer attached to this request: " +
                detached.joinToString(", ") { "inbox/${it.substringAfterLast('/')}" } +
                ". Only the most recent image is sent; ask to share them again if needed."
        val prepared = if (latestImage == null) withProjectStatus else withProjectStatus.flatMap { message ->
            if (message !== latestImage) listOf(message) else {
                val base = if (missing.isEmpty()) listOf(message) else
                    withImageObservations(message, missing, "Shared image no longer available.",
                        latestImage.imagePaths.filter { it in encoded })
                if (notices.isBlank()) base else base + attachmentObservation(notices)
            }
        }
        val images = trailingImages(prepared, encode) + projectEncoded + userImages
        return BrowserShotDelivery.project(prepared, images) to images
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

    internal fun historyVideoFrames(messages: List<AgentMessage>): List<String> =
        messages.dropLast(1).flatMap { it.videoFramePaths() }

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

    internal fun projectImageInputs(messages: List<AgentMessage>): Map<String, ProjectImageInput> {
        val results = messages.asReversed().asSequence().takeWhile { it.role != AgentRole.User }
            .filter { it.role == AgentRole.Tool }
            .flatMap { it.toolResults.asReversed().asSequence() }
        val frames = results.firstOrNull { it.videoFrames.isNotEmpty() }?.let { result ->
            result.videoFrames.map { projectKey(result, it) to it }
        }.orEmpty()
        val images = results
            .flatMap { result -> result.projectImages.asReversed().asSequence().map { projectKey(result, it) to it } }
            .distinctBy { (_, input) -> input.path }
            .take(4)
        return (images.toList() + frames).toMap()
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
        hasTrailingImages(messages) || messages.any { it.imagePaths.isNotEmpty() }
}

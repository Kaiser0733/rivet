package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.ProjectImageInput
import com.kaiser.rivet.agent.attachmentObservation
import com.kaiser.rivet.agent.evenlySpaced
import com.kaiser.rivet.agent.videoFramePaths
import com.kaiser.rivet.chat.DurableMediaPaths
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
        if (support is VisionSupport.Unsupported) {
            val projectImages = projectImageInputs(messages)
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

        val cap = videoFrameLimit?.coerceAtLeast(0)
        val encodeFile = encode ?: ImageAttachmentEncoder::encodeForWire
        val encodeShot = encode ?: ImageAttachmentEncoder::encodeBrowserShot
        val images = LinkedHashMap<String, EncodedImage>()
        fun remaining(): Int = cap?.let { (it - images.size).coerceAtLeast(0) } ?: Int.MAX_VALUE

        // Allocate capacity strictly in message order so later turns append onto the
        // existing prefix and never displace earlier photos, screenshots, or video frames.
        val prepared = buildList {
            for (message in messages) {
                when {
                    message.role == AgentRole.User && message.imagePaths.isNotEmpty() -> {
                        val framePaths = message.videoFramePaths()
                        val photoPaths = message.imagePaths.dropLast(framePaths.size)
                        val available = mutableListOf<String>()
                        val missing = mutableListOf<String>()
                        val omittedPhotos = mutableListOf<String>()

                        for (path in photoPaths) {
                            val key = userKey(path)
                            if (key in images) {
                                available += path
                                continue
                            }
                            if (remaining() <= 0) {
                                omittedPhotos += path
                                continue
                            }
                            val encoded = encodeFile(path)
                            if (encoded != null) {
                                images[key] = encoded
                                available += path
                            } else {
                                missing += path
                            }
                        }

                        var videoOmittedByCap = false
                        if (framePaths.isNotEmpty()) {
                            val budget = remaining()
                            if (budget <= 0) {
                                videoOmittedByCap = true
                            } else {
                                val selectedFrames = if (cap == null) framePaths else evenlySpaced(framePaths, budget)
                                for (path in selectedFrames) {
                                    val key = userKey(path)
                                    if (key in images) {
                                        available += path
                                        continue
                                    }
                                    val encoded = encodeFile(path)
                                    if (encoded != null) {
                                        images[key] = encoded
                                        available += path
                                    } else {
                                        missing += path
                                    }
                                }
                            }
                        }

                        if (missing.isEmpty() && omittedPhotos.isEmpty() && !videoOmittedByCap) {
                            add(message)
                        } else {
                            val cleaned = message.copy(
                                userImagePath = available.firstOrNull(),
                                userImagePaths = available.drop(1),
                            )
                            val notes = buildList {
                                missing.forEach {
                                    add("Shared image: inbox/${it.substringAfterLast('/')}. Shared image no longer available.")
                                }
                                omittedPhotos.forEach {
                                    add("Shared image: inbox/${it.substringAfterLast('/')}. Not attached because this model's image limit ($cap) was reached.")
                                }
                                if (videoOmittedByCap) {
                                    val names = message.videoAttachments.map { it.name }
                                    val label = if (names.isNotEmpty()) "Attached video (${names.joinToString()})"
                                        else "Shared image: inbox/${framePaths.first().substringAfterLast('/')}"
                                    add("$label. Frames not attached because this model's image limit ($cap) was reached.")
                                }
                            }
                            add(cleaned)
                            if (notes.isNotEmpty()) add(attachmentObservation(notes.joinToString("\n")))
                        }
                    }

                    message.role == AgentRole.Tool -> {
                        val latestShot = message.toolResults.lastOrNull {
                            it.name == "browser_shot" && !it.imagePath.isNullOrBlank()
                        }
                        val updatedResults = message.toolResults.map { result ->
                            val shotPath = result.imagePath?.takeIf { it.isNotBlank() }
                            if (shotPath != null && (result.name != "browser_shot" || result === latestShot)) {
                                if (result.callId !in images && remaining() > 0) {
                                    if (result.name != "browser_shot") {
                                        encodeFile(shotPath)?.let { images[result.callId] = it }
                                    } else {
                                        val image = encodeShot(shotPath)
                                        if (image != null && image.base64.length in 1..ImageAttachmentEncoder.SHOT_BASE64_LIMIT) {
                                            images[result.callId] = image
                                        }
                                    }
                                }
                            }

                            val unavailable = mutableListOf<ProjectImageInput>()
                            val capped = mutableListOf<ProjectImageInput>()
                            for (input in result.projectImages) {
                                val key = projectKey(result, input)
                                if (key in images) continue
                                if (remaining() <= 0) {
                                    capped += input
                                    continue
                                }
                                val encoded = encodeFile(input.cachePath)
                                if (encoded != null) images[key] = encoded else unavailable += input
                            }

                            if (result.videoFrames.isNotEmpty()) {
                                val budget = remaining()
                                if (budget <= 0) {
                                    capped.addAll(result.videoFrames)
                                } else {
                                    val selectedFrames = if (cap == null) result.videoFrames
                                        else evenlySpaced(result.videoFrames, budget)
                                    for (input in selectedFrames) {
                                        val key = projectKey(result, input)
                                        if (key in images) continue
                                        val encoded = encodeFile(input.cachePath)
                                        if (encoded != null) images[key] = encoded else unavailable += input
                                    }
                                }
                            }

                            withResultProjectImageStatus(result, unavailable, capped, cap)
                        }
                        add(if (updatedResults == message.toolResults) message else message.copy(toolResults = updatedResults))
                    }

                    else -> add(message)
                }
            }
        }
        return BrowserShotDelivery.projectAll(prepared, images) to images
    }

    /**
     * Returns true when the latest user turn carries media on disk that could not fit under
     * the image cap (any dropped still photo, or a video with zero attached frames).
     */
    internal fun trailingUserMediaOmittedUnderCap(
        source: List<AgentMessage>,
        images: Map<String, EncodedImage>,
    ): Boolean {
        val last = source.lastOrNull { message ->
            message.role != AgentRole.Context &&
                !(message.role == AgentRole.User && message.provenance != null)
        } ?: return false
        if (last.role != AgentRole.User || last.imagePaths.isEmpty()) return false
        val framePaths = last.videoFramePaths()
        val photoPaths = last.imagePaths.dropLast(framePaths.size)
        if (photoPaths.any { path -> userKey(path) !in images && DurableMediaPaths.isFile(path) }) {
            return true
        }
        if (framePaths.isEmpty()) return false
        val anyFrameAttached = framePaths.any { path -> userKey(path) in images }
        return !anyFrameAttached && framePaths.any { DurableMediaPaths.isFile(it) }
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
        if (missing.isEmpty()) result else applyProjectImageNote(result, note, "$note Files: ${missing.joinToString { it.path }}")
    })

    private fun withResultProjectImageStatus(
        result: AgentToolResult,
        unavailable: List<ProjectImageInput>,
        capped: List<ProjectImageInput>,
        cap: Int?,
    ): AgentToolResult {
        if (unavailable.isEmpty() && capped.isEmpty()) return result
        val capNote = "Not attached because this model's image limit ($cap) was reached."
        val loadNote = "Rivet couldn't load these images for the model."
        val summary = when {
            unavailable.isNotEmpty() && capped.isNotEmpty() -> "$loadNote $capNote"
            capped.isNotEmpty() -> capNote
            else -> loadNote
        }
        val detail = buildList {
            if (unavailable.isNotEmpty()) add("$loadNote Files: ${unavailable.joinToString { it.path }}")
            if (capped.isNotEmpty()) add("$capNote Files: ${capped.joinToString { it.path }}")
        }.joinToString(" ")
        return applyProjectImageNote(result, summary, detail)
    }

    private fun applyProjectImageNote(
        result: AgentToolResult,
        imageInputStatus: String,
        visionNote: String,
    ): AgentToolResult {
        val original = parseJsonObject(result.content) ?: JsonObject(mapOf("output" to JsonPrimitive(result.content)))
        val adjusted = if ("image_input" in original) original + ("image_input" to JsonPrimitive(imageInputStatus)) else original
        return result.copy(content = JsonObject(adjusted + ("vision_note" to JsonPrimitive(visionNote))).toString())
    }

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

package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AttachmentType
import com.kaiser.rivet.agent.MediaInput
import com.kaiser.rivet.agent.MAX_VIDEO_FRAMES
import com.kaiser.rivet.agent.VideoAttachment
import com.kaiser.rivet.agent.VideoRoute
import com.kaiser.rivet.agent.attachmentType
import com.kaiser.rivet.agent.prepareVideo
import com.kaiser.rivet.agent.videoRefusal
import com.kaiser.rivet.agent.videoRoute
import com.kaiser.rivet.provider.InputCapability
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ResolvedInputs
import com.kaiser.rivet.provider.VisionCapability
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class AttachmentRoute { File, Image, Frames, Inline }

internal data class AttachmentDecision(val route: AttachmentRoute? = null, val refusal: String? = null)

internal fun attachmentDecision(type: InputModality?, inputs: ResolvedInputs, hasWireFormat: Boolean,
                                bytes: Long): AttachmentDecision {
    if (type == InputModality.Video) {
        videoRefusal(bytes)?.let { return AttachmentDecision(refusal = it) }
        return when (videoRoute(inputs[InputModality.Image] == true, inputs[type] == true, hasWireFormat)) {
            VideoRoute.Frames -> AttachmentDecision(AttachmentRoute.Frames)
            VideoRoute.Native -> inlineDecision(bytes)
            VideoRoute.Refused -> AttachmentDecision(refusal = "This model can't watch videos — it takes no images or video.")
        }
    }
    return when (type) {
        InputModality.Image -> if (inputs[type] == false) AttachmentDecision(refusal = "This model can't take images.")
            else AttachmentDecision(AttachmentRoute.Image)
        InputModality.Audio, InputModality.Pdf -> {
            val label = if (type == InputModality.Pdf) "PDFs" else "audio"
            when {
                inputs[type] != true -> AttachmentDecision(refusal = "This model can't take $label.")
                !hasWireFormat -> AttachmentDecision(refusal = "This provider can't attach $label.")
                else -> inlineDecision(bytes)
            }
        }
        InputModality.Text -> if (inputs[type] == false) AttachmentDecision(refusal = "This model can't take text files.")
            else AttachmentDecision(AttachmentRoute.File)
        null -> AttachmentDecision(AttachmentRoute.File)
        InputModality.Video -> error("Video is handled above.")
    }
}

private fun inlineDecision(bytes: Long): AttachmentDecision =
    if (bytes <= MAX_INLINE_MEDIA_BYTES) AttachmentDecision(AttachmentRoute.Inline)
    else AttachmentDecision(refusal = "This provider accepts up to 8 MB of inline media.")

internal suspend fun prepareAttachment(file: File, cache: File, config: ProviderConfig?):
    Pair<ComposerAttachment?, String?> = withContext(Dispatchers.IO) {
    val type = attachmentType(file)
    val inputs = config?.let { InputCapability.resolve(it) } ?: ResolvedInputs(emptyMap())
    val size = file.length()
    val decision = attachmentDecision(type?.input, inputs, type != null && config?.hasMediaWire(type) == true, size)
    val route = decision.route ?: return@withContext null to decision.refusal
    val placement = "inbox/${file.name}"
    val attachment = when (route) {
        AttachmentRoute.File -> ComposerAttachment(file.name, false,
            SharedFileCopy.draft(file, type?.mime.orEmpty(), trustFileName = false), size)
        AttachmentRoute.Image -> ComposerAttachment(file.name, true, bytes = size)
        AttachmentRoute.Inline -> {
            val media = requireNotNull(type)
            val video = if (media.input == InputModality.Video) {
                prepareVideo(file, cache, VideoRoute.Native).also {
                    if (it.durationMs == null) return@withContext null to it.note
                }
            } else null
            val label = video?.note ?: "Attached ${media.input.label}: $placement."
            ComposerAttachment(file.name, false, label, size,
                media = listOf(MediaInput(media.input, file.absolutePath, media.mime)),
                video = video?.let { VideoAttachment(file.name, requireNotNull(it.durationMs), label, file.absolutePath) })
        }
        AttachmentRoute.Frames -> {
            val audioBytes = if (inputs[InputModality.Audio] == true &&
                config?.hasMediaWire(AttachmentType(InputModality.Audio, "audio/m4a")) == true) MAX_INLINE_MEDIA_BYTES else null
            val video = prepareVideo(file, cache, VideoRoute.Frames, audioBytes,
                config?.let { VisionCapability.learnedImageCap(it) } ?: MAX_VIDEO_FRAMES)
            if (video.frames.isEmpty()) return@withContext null to video.note
            val note = "${video.note}\nVideo: $placement"
            ComposerAttachment(file.name, false, note, size,
                video.frames.map { it.path }, listOfNotNull(video.audio),
                video = VideoAttachment(file.name, requireNotNull(video.durationMs), note,
                    file.absolutePath, video.frames.size))
        }
    }
    attachment to null
}

package com.kaiser.rivet.agent

import com.kaiser.rivet.chat.MAX_INLINE_MEDIA_BYTES
import com.kaiser.rivet.chat.hasMediaWire
import com.kaiser.rivet.provider.InputCapability
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ResolvedInputs
import com.kaiser.rivet.provider.VisionCapability
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ProjectVideoRead(
    val note: String,
    val size: Long? = null,
    val frames: List<ProjectImageInput> = emptyList(),
    val media: List<MediaInput> = emptyList(),
)

internal suspend fun projectVideoRead(
    workspace: SafWorkspace, cache: File, config: ProviderConfig, relative: String,
    inputs: ResolvedInputs = InputCapability.resolve(config),
    images: Boolean = inputs[InputModality.Image] == true,
): ProjectVideoRead = withContext(Dispatchers.IO) {
    val path = presentablePath(relative)
    val entry = try {
        workspace.stat(path)
    } catch (_: WorkspaceFailure) {
        return@withContext ProjectVideoRead("The project file could not be opened.")
    }
    if (entry.directory) return@withContext ProjectVideoRead("This file is not a video.", entry.size)
    val video = inputs[InputModality.Video] == true
    if (videoRoute(images, video, config.hasMediaWire(AttachmentType(InputModality.Video, "video/mp4"))) == VideoRoute.Refused) {
        return@withContext ProjectVideoRead("This model can't watch videos — it takes no images or video.", entry.size)
    }
    entry.size?.let { videoRefusal(it) }?.let { return@withContext ProjectVideoRead(it, entry.size) }
    cache.mkdirs()
    val file = File.createTempFile("project-video-", ".tmp", cache)
    var retain = false
    try {
        file.outputStream().use { workspace.copyFileTo(path, it, MAX_VIDEO_BYTES) }
        val size = file.length()
        val type = attachmentType(file)?.takeIf { it.input == InputModality.Video }
            ?: return@withContext ProjectVideoRead("This file is not a video.", size)
        val route = videoRoute(images, video, config.hasMediaWire(type))
        if (route == VideoRoute.Native && size > MAX_INLINE_MEDIA_BYTES) {
            return@withContext ProjectVideoRead("This provider accepts up to 8 MB of inline media.", size)
        }
        val audioBytes = if (inputs[InputModality.Audio] == true &&
            config.hasMediaWire(AttachmentType(InputModality.Audio, "audio/m4a"))) MAX_INLINE_MEDIA_BYTES else null
        val prepared = prepareVideo(file, cache, route, audioBytes,
            VisionCapability.learnedImageCap(config) ?: MAX_VIDEO_FRAMES)
        retain = route == VideoRoute.Native && prepared.durationMs != null
        val media = if (retain) listOf(MediaInput(InputModality.Video, file.absolutePath, type.mime))
            else listOfNotNull(prepared.audio)
        val frames = prepared.frames.map { frame ->
            ProjectImageInput("$relative (" + videoTimestamp(frame.timeMs) + ")", frame.path)
        }
        ProjectVideoRead(prepared.note, size, frames, media)
    } catch (e: WorkspaceFailure) {
        val note = if (e.reason == WorkspaceFailure.Reason.LIMIT) "Videos must be 50 MB or smaller."
            else "The project video could not be opened."
        ProjectVideoRead(note, entry.size)
    } catch (_: IOException) {
        ProjectVideoRead("The project video could not be opened.", entry.size)
    } finally {
        if (!retain) file.delete()
    }
}

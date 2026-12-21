package com.kaiser.rivet.agent

import com.kaiser.rivet.provider.InputModality
import java.io.File
import kotlinx.serialization.Serializable

@Serializable
data class VideoAttachment(
    val name: String,
    val durationMs: Long,
    val modelNote: String,
    val path: String? = null,
    val frameCount: Int = 0,
)

internal data class VideoTile(val video: VideoAttachment, val thumbnail: String?)

internal data class UserMessageDisplay(
    val text: String,
    val images: List<String>,
    val videos: List<VideoTile>,
)

internal fun AgentMessage.userDisplay(): UserMessageDisplay {
    val videos = attachedVideos()
    val images = imagePaths
    if (videos.isEmpty()) return UserMessageDisplay(text, images, emptyList())
    val frameCount = videos.sumOf { it.frameCount }
    var nextFrame = (images.size - frameCount).coerceAtLeast(0)
    val paragraphs = text.split("\n\n").toMutableList()
    for (video in videos.asReversed()) {
        val index = paragraphs.lastIndexOf(video.modelNote)
        if (index >= 0) paragraphs.removeAt(index)
    }
    val visibleNotes = attachmentObservations.filterNot { note -> videos.any { it.modelNote == note } }
    val shownText = (listOf(paragraphs.joinToString("\n\n")) + visibleNotes)
        .filter(String::isNotBlank).joinToString("\n\n")
    return UserMessageDisplay(shownText, images.dropLast(minOf(frameCount, images.size)),
        videos.map { video ->
            val thumbnail = images.getOrNull(nextFrame).takeIf { video.frameCount > 0 }
            nextFrame += video.frameCount
            VideoTile(video, thumbnail)
        })
}

internal fun AgentMessage.videoFramePaths(): List<String> =
    imagePaths.takeLast(attachedVideos().sumOf { it.frameCount })

private val framesNote = Regex("""Attached video \((\d+):(\d{2})\)\. Frames in order: (\d+:\d{2}(?:, \d+:\d{2})*)\nVideo: inbox/([^\n]+)""")
private val nativeNote = Regex("""Attached video \((\d+):(\d{2})\)\.""")

private fun AgentMessage.attachedVideos(): List<VideoAttachment> {
    if (role != AgentRole.User) return emptyList()
    if (videoAttachments.isNotEmpty()) return videoAttachments
    val frames = imagePaths.takeLastWhile { path ->
        val file = File(path)
        file.parentFile?.name == "video-input" && file.name.startsWith("frame-") && file.extension == "jpg"
    }
    val native = mediaInputs.filter { it.modality == InputModality.Video }
    if (frames.isEmpty() && native.isEmpty()) return emptyList()
    var nativeIndex = 0
    var frameCount = 0
    val videos = text.split("\n\n").mapNotNull { paragraph ->
        val frame = framesNote.matchEntire(paragraph)
        if (frame != null) {
            val duration = frame.durationMs() ?: return@mapNotNull null
            val count = frame.groupValues[3].count { it == ',' } + 1
            frameCount += count
            VideoAttachment(frame.groupValues[4], duration, paragraph, frameCount = count)
        } else {
            val match = nativeNote.matchEntire(paragraph) ?: return@mapNotNull null
            val duration = match.durationMs() ?: return@mapNotNull null
            val input = native.getOrNull(nativeIndex++) ?: return@mapNotNull null
            VideoAttachment(File(input.path).name, duration, paragraph, input.path)
        }
    }
    return videos.filter { it.frameCount == 0 || frameCount == frames.size }
}

private fun MatchResult.durationMs(): Long? {
    val minutes = groupValues[1].toLongOrNull() ?: return null
    if (minutes > Long.MAX_VALUE / 60_000 - 1) return null
    return minutes * 60_000 + groupValues[2].toLong() * 1_000
}

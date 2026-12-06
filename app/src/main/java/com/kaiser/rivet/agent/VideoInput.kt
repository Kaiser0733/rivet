package com.kaiser.rivet.agent

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import com.kaiser.rivet.provider.InputModality
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal const val MAX_VIDEO_BYTES = 50L * 1024 * 1024
internal const val MAX_VIDEO_DURATION_MS = 10 * 60 * 1000L
internal const val MAX_VIDEO_FRAMES = 20
private const val MAX_FRAME_EDGE = 768

internal fun videoSamplingPlan(durationMs: Long, maxFrames: Int = MAX_VIDEO_FRAMES): List<Long> {
    if (durationMs !in 1..MAX_VIDEO_DURATION_MS) return emptyList()
    val frames = maxFrames.coerceIn(1, MAX_VIDEO_FRAMES)
    val interval = maxOf(2_000L, (durationMs + frames - 1) / frames)
    return (0 until frames).map { it * interval }.takeWhile { it < durationMs }
}

/** Keeps the first and last item and spreads the rest evenly; never exceeds [limit]. */
internal fun <T> evenlySpaced(items: List<T>, limit: Int): List<T> {
    if (limit <= 0) return emptyList()
    if (items.size <= limit) return items
    if (limit == 1) return listOf(items.first())
    val step = (items.size - 1).toDouble() / (limit - 1)
    return (0 until limit).map { index ->
        items[(index * step).roundToInt().coerceIn(0, items.lastIndex)]
    }
}

internal fun videoTimestamp(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

internal enum class VideoRoute { Frames, Native, Refused }

internal fun videoRoute(images: Boolean, video: Boolean, nativeWire: Boolean): VideoRoute = when {
    images -> VideoRoute.Frames
    video && nativeWire -> VideoRoute.Native
    else -> VideoRoute.Refused
}

internal fun videoRefusal(bytes: Long, durationMs: Long? = null): String? = when {
    bytes > MAX_VIDEO_BYTES -> "Videos must be 50 MB or smaller."
    durationMs != null && durationMs > MAX_VIDEO_DURATION_MS -> "Videos must be 10 minutes or shorter."
    durationMs != null && durationMs <= 0 -> "Couldn't read the video's duration."
    else -> null
}

internal data class VideoFrame(val path: String, val timeMs: Long)

internal data class PreparedVideo(val note: String, val durationMs: Long? = null,
                                  val frames: List<VideoFrame> = emptyList(), val audio: MediaInput? = null)

internal suspend fun prepareVideo(
    file: File, cache: File, route: VideoRoute, audioBytes: Long? = null,
    maxFrames: Int = MAX_VIDEO_FRAMES,
): PreparedVideo = withContext(Dispatchers.IO) {
    videoRefusal(file.length())?.let { return@withContext PreparedVideo(it) }
    if (route == VideoRoute.Refused) {
        return@withContext PreparedVideo("This model can't watch videos — it takes no images or video.")
    }
    val retriever = MediaMetadataRetriever()
    val frames = mutableListOf<VideoFrame>()
    var completed = false
    try {
        retriever.setDataSource(file.absolutePath)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        videoRefusal(file.length(), duration)?.let { return@withContext PreparedVideo(it) }
        if (route == VideoRoute.Native) return@withContext PreparedVideo("Attached video (${videoTimestamp(duration)}).", duration)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val (targetWidth, targetHeight) = frameSize(width, height)
        check(width > 0 && height > 0)
        cache.mkdirs()
        for (time in videoSamplingPlan(duration, maxFrames)) {
            coroutineContext.ensureActive()
            val bitmap = if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(time * 1_000, MediaMetadataRetriever.OPTION_CLOSEST, targetWidth, targetHeight)
            } else retriever.getFrameAtTime(time * 1_000, MediaMetadataRetriever.OPTION_CLOSEST)
            if (bitmap == null) continue
            val frame = File.createTempFile("frame-", ".jpg", cache)
            frames += VideoFrame(frame.absolutePath, time)
            try {
                writeVideoFrame(bitmap, frame)
            } finally {
                bitmap.recycle()
            }
        }
        if (frames.isEmpty()) return@withContext PreparedVideo("Couldn't read frames from this video.")
        val audio = audioBytes?.let { extractAudio(file, cache, it) }
        completed = true
        val timeline = frames.joinToString(", ") { videoTimestamp(it.timeMs) }
        PreparedVideo("Attached video (${videoTimestamp(duration)}). Frames in order: $timeline", duration, frames, audio)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        PreparedVideo("Couldn't read frames from this video.")
    } finally {
        runCatching { retriever.release() }
        if (!completed) frames.forEach { File(it.path).delete() }
    }
}

private fun frameSize(width: Int, height: Int): Pair<Int, Int> {
    val scale = MAX_FRAME_EDGE.toDouble() / maxOf(width, height, MAX_FRAME_EDGE)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

private fun writeVideoFrame(bitmap: Bitmap, file: File) {
    val (width, height) = frameSize(bitmap.width, bitmap.height)
    val frame = if (width == bitmap.width && height == bitmap.height) bitmap
        else Bitmap.createScaledBitmap(bitmap, width, height, true)
    try {
        if (!file.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 78, it) }) {
            throw IOException("Couldn't save the video frame.")
        }
    } finally {
        if (frame !== bitmap) frame.recycle()
    }
}

private suspend fun extractAudio(source: File, cache: File, maxBytes: Long): MediaInput? {
    val extractor = MediaExtractor()
    var output: File? = null
    var complete = false
    try {
        extractor.setDataSource(source.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } ?: return null
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val file = File.createTempFile("audio-", ".m4a", cache)
        output = file
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val outputTrack = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) return null
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                total += size
                if (size > buffer.capacity() || total > maxBytes) return null
                info.set(0, size, extractor.sampleTime, 0)
                muxer.writeSampleData(outputTrack, buffer, info)
                extractor.advance()
            }
            if (total == 0L) return null
            muxer.stop()
        } finally {
            muxer.release()
        }
        if (file.length() > maxBytes) return null
        complete = true
        return MediaInput(InputModality.Audio, file.absolutePath, "audio/m4a", extractedTrack = true)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    } finally {
        extractor.release()
        if (!complete) output?.delete()
    }
}

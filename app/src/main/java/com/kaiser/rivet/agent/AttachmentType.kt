package com.kaiser.rivet.agent

import android.media.MediaExtractor
import android.media.MediaFormat
import com.kaiser.rivet.provider.InputModality
import java.io.File
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal data class AttachmentType(val input: InputModality, val mime: String)

private enum class MediaContainer { Mp4, QuickTime, WebM, Ogg, TransportStream }

internal fun attachmentType(file: File): AttachmentType? {
    val prefix = ByteArray(minOf(file.length(), 4096L).toInt())
    DataInputStream(file.inputStream()).use { it.readFully(prefix) }
    val signature = String(prefix, Charsets.ISO_8859_1)
    fun at(offset: Int, marker: String) = signature.startsWith(marker, offset)
    val first = prefix.getOrNull(0)?.toInt()?.and(255)
    val second = prefix.getOrNull(1)?.toInt()?.and(255)
    val image = when {
        at(0, "\u0089PNG\r\n\u001a\n") -> "image/png"
        first == 255 && second == 216 && prefix.getOrNull(2) == (-1).toByte() -> "image/jpeg"
        at(0, "GIF87a") || at(0, "GIF89a") -> "image/gif"
        at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
        at(0, "BM") && at(6, "\u0000\u0000\u0000\u0000") -> "image/bmp"
        at(4, "ftyp") && (at(8, "avif") || at(8, "avis")) -> "image/avif"
        at(4, "ftyp") && listOf("heic", "heix", "hevc", "hevx", "mif1", "msf1").any { at(8, it) } -> "image/heif"
        else -> null
    }
    if (image != null) return AttachmentType(InputModality.Image, image)
    if (at(0, "%PDF-")) return AttachmentType(InputModality.Pdf, "application/pdf")

    val audio = when {
        at(0, "RIFF") && at(8, "WAVE") -> "audio/wav"
        at(0, "FORM") && (at(8, "AIFF") || at(8, "AIFC")) -> "audio/aiff"
        at(0, "fLaC") -> "audio/flac"
        at(0, "ID3") && prefix.getOrNull(3) in listOf<Byte>(2, 3, 4) -> "audio/mp3"
        first == 255 && second != null && second and 0xf6 == 0xf0 -> "audio/aac"
        first == 255 && second != null && second and 0xe0 == 0xe0 -> "audio/mp3"
        else -> null
    }
    if (audio != null) return AttachmentType(InputModality.Audio, audio)
    val container = when {
        at(4, "ftyp") && at(8, "qt  ") -> MediaContainer.QuickTime
        at(4, "ftyp") -> MediaContainer.Mp4
        at(4, "moov") || at(4, "mdat") -> MediaContainer.QuickTime
        at(0, "\u001aE\u00df\u00a3") -> MediaContainer.WebM
        at(0, "OggS") -> MediaContainer.Ogg
        first == 0x47 && prefix.getOrNull(188) == 0x47.toByte() && prefix.getOrNull(376) == 0x47.toByte() ->
            MediaContainer.TransportStream
        else -> null
    }
    if (container != null) return container.trackType(file)
    if (prefix.isEmpty() || signature.any { it.code < 32 && it !in "\r\n\t" }) return null
    val utf8 = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
    val result = utf8.decode(ByteBuffer.wrap(prefix), java.nio.CharBuffer.allocate(prefix.size), prefix.size < 4096)
    return if (result.isError) null else AttachmentType(InputModality.Text, "text/plain")
}

private fun MediaContainer.trackType(file: File): AttachmentType? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val tracks = (0 until extractor.trackCount).mapNotNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
        }
        if (tracks.any { it.startsWith("video/") }) {
            val mime = when (this) {
                MediaContainer.Mp4 -> "video/mp4"
                MediaContainer.QuickTime -> "video/quicktime"
                MediaContainer.WebM -> "video/webm"
                MediaContainer.Ogg -> "video/ogg"
                MediaContainer.TransportStream -> "video/mp2t"
            }
            return AttachmentType(InputModality.Video, mime)
        }
        if (tracks.none { it.startsWith("audio/") }) return null
        val mime = when (this) {
            MediaContainer.Mp4, MediaContainer.QuickTime -> "audio/m4a"
            MediaContainer.WebM -> "audio/webm"
            MediaContainer.Ogg -> "audio/ogg"
            MediaContainer.TransportStream -> return null
        }
        return AttachmentType(InputModality.Audio, mime)
    } catch (_: Exception) {
        return null
    } finally {
        extractor.release()
    }
}

package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AttachmentType
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType

// Leave room for base64 expansion and the image frames in Gemini's request.
internal const val MAX_INLINE_MEDIA_BYTES = 8L * 1024 * 1024
private val geminiAudio = setOf("audio/wav", "audio/mp3", "audio/aiff", "audio/aac", "audio/ogg",
    "audio/flac", "audio/mpeg", "audio/m4a", "audio/webm")
private val geminiVideo = setOf("video/mp4", "video/webm", "video/quicktime")

internal fun ProviderConfig.hasMediaWire(type: AttachmentType): Boolean =
    this.type == ProviderType.Gemini && when (type.input) {
        InputModality.Audio -> type.mime in geminiAudio
        InputModality.Video -> type.mime in geminiVideo
        InputModality.Pdf -> type.mime == "application/pdf"
        else -> false
    }

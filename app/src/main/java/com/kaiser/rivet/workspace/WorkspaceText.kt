package com.kaiser.rivet.workspace

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import okio.utf8Size

data class TextSnapshot(val path: WorkspacePath, val text: String, val sha256: String, val size: Long, val modifiedTime: Long?)
data class TextEdit(val oldText: String, val newText: String)

object WorkspaceText {
    const val LARGE_FILE_BYTES = 1024 * 1024
    // Whole-document edits may temporarily hold original bytes, decoded text, replacement,
    // encoded bytes and verification bytes at the same time.
    const val MAX_BYTES = 16 * 1024 * 1024

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun readBounded(input: InputStream, limit: Int = MAX_BYTES, checkCancelled: () -> Unit = {}): ByteArray {
        require(limit in 0..MAX_BYTES)
        val output = object : ByteArrayOutputStream(minOf(limit, 8192)) {
            // The stream never escapes, so a full buffer needn't be copied.
            fun finish(): ByteArray = if (count == buf.size) buf else toByteArray()
        }
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (count < 0) break
            if (output.size() + count > limit) throw WorkspaceFailure(WorkspaceFailure.Reason.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        return output.finish()
    }

    fun isBinaryMime(mime: String, name: String = ""): Boolean {
        val type = mime.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
        if (type.endsWith("+xml")) return false
        val strongMime = type.startsWith("image/") || type.startsWith("audio/") || type.startsWith("video/") ||
            type.startsWith("font/") || type in setOf("application/pdf", "application/zip", "application/gzip")
        if (!strongMime) return false
        // Providers can call TypeScript video/mp2t. Only a matching binary
        // filename supports an early MIME rejection; other bytes are decoded.
        val extension = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        return name.isEmpty() || extension in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic",
            "mp3", "wav", "ogg", "flac", "m4a", "mp4", "mov", "mkv", "webm", "avi",
            "ttf", "otf", "woff", "woff2", "pdf", "zip", "gz", "jar", "apk")
    }

    // The control bytes no text file legitimately carries. A region read applies the
    // same rule to its slice, so paging cannot turn a binary file into text.
    fun isBinaryText(bytes: ByteArray): Boolean =
        bytes.any { (it.toInt() and 255) in 0..8 || (it.toInt() and 255) in 14..31 || it == 127.toByte() }

    fun decode(bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw WorkspaceFailure(WorkspaceFailure.Reason.TOO_LARGE)
        if (isBinaryText(bytes)) throw WorkspaceFailure(WorkspaceFailure.Reason.BINARY)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.BINARY)
        }
    }

    fun encode(text: String): ByteArray {
        if (text.length > MAX_BYTES) throw WorkspaceFailure(WorkspaceFailure.Reason.TOO_LARGE)
        val size = text.utf8Size()
        if (size > MAX_BYTES) {
            // codePoints combines valid pairs, leaving only unpaired surrogates in this range.
            if (text.codePoints().anyMatch { it in 0xd800..0xdfff }) throw WorkspaceFailure(WorkspaceFailure.Reason.BINARY)
            throw WorkspaceFailure(WorkspaceFailure.Reason.TOO_LARGE)
        }
        val bytes = ByteArray(size.toInt())
        val output = ByteBuffer.wrap(bytes)
        val encoder = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val status = encoder.encode(CharBuffer.wrap(text), output, true)
        if (!status.isUnderflow || !encoder.flush(output).isUnderflow ||
            output.hasRemaining() || isBinaryText(bytes)
        ) {
            throw WorkspaceFailure(WorkspaceFailure.Reason.BINARY)
        }
        return bytes
    }

    fun snapshot(path: WorkspacePath, bytes: ByteArray, modified: Long?) =
        TextSnapshot(path, decode(bytes), sha256(bytes), bytes.size.toLong(), modified)

    fun requireHash(bytes: ByteArray, expected: String) {
        if (sha256(bytes) != expected) throw WorkspaceFailure(WorkspaceFailure.Reason.CONFLICT)
    }

    fun patch(text: String, edits: List<TextEdit>): String {
        if (edits.isEmpty() || edits.size > 100) throw WorkspaceFailure(WorkspaceFailure.Reason.PATCH)
        var candidate = text
        for (edit in edits) {
            val index = candidate.indexOf(edit.oldText)
            if (edit.oldText.isEmpty() || index < 0 || candidate.indexOf(edit.oldText, index + 1) >= 0) {
                throw WorkspaceFailure(WorkspaceFailure.Reason.PATCH)
            }
            if (candidate.length.toLong() - edit.oldText.length + edit.newText.length > MAX_BYTES) {
                throw WorkspaceFailure(WorkspaceFailure.Reason.TOO_LARGE)
            }
            candidate = candidate.replaceRange(index, index + edit.oldText.length, edit.newText)
        }
        encode(candidate)
        return candidate
    }
}

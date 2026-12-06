package com.kaiser.rivet.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.kaiser.rivet.runtime.ProjectDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.UUID

internal object SharedFileCopy {
    const val INLINE_BYTES = 8 * 1024

    fun inbox(context: Context) = File(context.cacheDir, "shared-in/inbox")

    fun sessionInbox(context: Context, sessionId: String?): File =
        File(inbox(context), "session-" + (sessionId ?: "current"))

    fun moveToSession(context: Context, file: File, sessionId: String?): File {
        val directory = sessionInbox(context, sessionId)
        directory.mkdirs()
        val preferred = File(directory, file.name)
        val destination = if (preferred.exists()) File(directory, "${UUID.randomUUID()}-${file.name}") else preferred
        if (!file.renameTo(destination)) throw IOException("Could not save the shared file in the session")
        return destination
    }

    fun isZip(file: File): Boolean = file.inputStream().use {
        it.read() == 0x50 && it.read() == 0x4b && when (it.read()) {
            3 -> it.read() == 4
            5 -> it.read() == 6
            else -> false
        }
    }

    fun pickedName(source: Uri, fallback: String): String =
        cleanName(source.lastPathSegment?.substringAfterLast(':')) ?: fallback

    suspend fun copy(
        context: Context, source: Uri, fallback: String, onName: (String) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        if (source.scheme != "content") throw IOException("Rivet couldn't open this attachment. Share it from its app.")
        val resolver = context.contentResolver
        val displayName = runCatching {
            resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        val name = cleanName(displayName)?.also(onName) ?: fallback
        val dir = inbox(context)
        dir.mkdirs()
        val preferred = File(dir, name)
        val target = if (preferred.createNewFile()) preferred else File(dir, "${UUID.randomUUID()}-$name")
        try {
            val input = resolver.openInputStream(source) ?: throw IOException("No shared file stream")
            input.use {
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > ProjectDownloader.MAX_DOWNLOAD_BYTES) throw TooLarge()
                        output.write(buffer, 0, count)
                    }
                }
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        target
    }

    private fun cleanName(name: String?): String? =
        name?.substringAfterLast('/')?.replace(Regex("[\\\\\\p{Cntrl}]"), "_")?.take(120)?.trimEnd('.')
            ?.takeIf { it.isNotBlank() && it !in setOf(".", "..") }

    fun chip(file: File): String =
        "Shared file `inbox/${file.name}` (${formatSize(file.length())})."

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun draft(file: File, mime: String, trustFileName: Boolean = true): String {
        val path = "inbox/${file.name}"
        val text = mime.startsWith("text/") ||
            mime in setOf("application/json", "application/xml", "application/javascript", "application/x-shellscript") ||
            (trustFileName && file.extension.lowercase() in setOf("kt", "kts", "java", "py", "js", "ts", "rs", "go", "sh", "md", "txt",
                "json", "xml", "yaml", "yml", "toml", "html", "css", "c", "cpp", "h", "rb", "sql"))
        if (!text) return "Shared file saved as `$path`."
        val size = file.length()
        val bytes = ByteArray(minOf(size, INLINE_BYTES.toLong()).toInt())
        DataInputStream(file.inputStream()).use { it.readFully(bytes) }
        val excerpt = bytes.toString(Charsets.UTF_8)
        val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(excerpt).maxOfOrNull { it.value.length } ?: 0) + 1))
        val label = if (size > INLINE_BYTES) "Shared file `$path` (truncated, full file saved)." else "Shared file `$path`"
        return "$label\n\n$fence\n$excerpt\n$fence"
    }

    class TooLarge : IOException("Shared files must be 64 MiB or smaller.")
}

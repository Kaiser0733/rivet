package com.kaiser.rivet.browser

import android.webkit.MimeTypeMap
import com.kaiser.rivet.workspace.GrantPath
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.WorkspaceFailure
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_BROWSER_UPLOAD_BYTES = 64L * 1024 * 1024

internal data class UploadSnapshot(
    val path: String, val name: String, val mime: String, val size: Long, val sha256: String,
)

internal class BrowserUploadSource(private val workspace: SafWorkspace?, private val inbox: File?) {
    suspend fun read(path: String, output: OutputStream?, limit: Long): UploadSnapshot {
        try {
            val route = GrantPath.parse(path)
            if (route.path.isRoot || !plainUploadLabel(path)) invalidPath()
            if (route.readOnly) {
                if (route.path.segments.size != 1 || inbox == null) invalidPath()
                return readInbox(path, route.path.name, inbox, output, limit)
            }
            if (route.grantId != null) invalidPath()
            val project = workspace ?: throw BrowserFailure("browser_upload_source", "No workspace is open.")
            val (entry, bytes) = project.readForUpload(route.path, output, limit)
            return UploadSnapshot(path, entry.path.name, mime(entry.path.name, entry.mimeType), bytes.size, bytes.sha256)
        } catch (e: WorkspaceFailure) {
            if (e.reason == WorkspaceFailure.Reason.INVALID_PATH) invalidPath()
            if (e.reason == WorkspaceFailure.Reason.LIMIT) tooLarge()
            throw BrowserFailure("browser_upload_source", "Cannot read the upload file: ${e.reason.name.lowercase()}.")
        } catch (_: IOException) {
            throw BrowserFailure("browser_upload_source", "Cannot read or stage the upload file.")
        } catch (_: SecurityException) {
            throw BrowserFailure("browser_upload_source", "Access to the upload file was denied.")
        }
    }

    private suspend fun readInbox(path: String, name: String, dir: File, out: OutputStream?, limit: Long) =
        withContext(Dispatchers.IO) {
            val root = dir.canonicalFile
            val file = File(root, name)
            if (file.canonicalFile != file || !file.isFile) {
                throw BrowserFailure("browser_upload_source", "The file is not in this session's inbox.")
            }
            if (file.length() > limit) tooLarge()
            val hash = MessageDigest.getInstance("SHA-256")
            var total = 0L
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) tooLarge()
                    hash.update(buf, 0, n)
                    out?.write(buf, 0, n)
                }
            }
            UploadSnapshot(path, name, mime(name, null), total, hash.digest().joinToString("") { "%02x".format(it) })
        }

    private fun mime(name: String, reported: String?): String {
        val declared = reported?.lowercase(Locale.ROOT)?.takeIf(MIME::matches)
        if (declared != null && declared != BINARY) return declared
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (extension) {
            "csv" -> "text/csv"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: BINARY
        }
    }

    private fun invalidPath(): Nothing = throw BrowserFailure("browser_upload_path",
        "Use a file in the open workspace or this session's inbox. Workers can use only workspace files.")
    private fun tooLarge(): Nothing = throw BrowserFailure("browser_upload_limit", "Uploads are limited to 64 MiB per call.")

    private companion object {
        const val BINARY = "application/octet-stream"
        val MIME = Regex("[a-z0-9][a-z0-9!#$%&'*+.^_`|~-]{0,126}/[a-z0-9][a-z0-9!#$%&'*+.^_`|~-]{0,126}")
    }
}

internal fun plainUploadLabel(value: String): Boolean = value.none {
    it.isISOControl() || it.category == CharCategory.FORMAT ||
        it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
}

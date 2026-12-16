package com.kaiser.rivet.runtime

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File

/** A SAF tree and a host shell see the same files; no storage is copied by the fixture. */
class LocalTreeForTermux : DocumentsProvider() {
    private val volume get() = Environment.getExternalStorageDirectory()
    lateinit var root: File
    var termuxIds = false
    var termuxDataMount: Pair<String, File>? = null

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: emptyArray())
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        rows(listOf(file(documentId)), projection)

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        rows(file(parentDocumentId).listFiles().orEmpty().asList(), projection)

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        file(documentId).toPath().startsWith(file(parentDocumentId).toPath())

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        require('/' !in displayName)
        val child = file(parentDocumentId).resolve(displayName)
        check(if (mimeType == Document.MIME_TYPE_DIR) child.mkdir() else child.createNewFile())
        return id(child)
    }

    override fun deleteDocument(documentId: String) { check(file(documentId).delete()) }

    override fun renameDocument(documentId: String, displayName: String): String {
        require('/' !in displayName)
        val original = file(documentId)
        val target = original.resolveSibling(displayName)
        check(!target.exists() && original.renameTo(target))
        return id(target)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?) =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))

    fun id(file: File): String {
        if (!termuxIds) return "primary:" + file.canonicalFile.relativeTo(volume.canonicalFile).invariantSeparatorsPath
        val (logical, actual) = termuxDataMount ?: return file.absolutePath
        return "$logical/${file.relativeTo(actual).invariantSeparatorsPath}"
    }

    private fun file(id: String): File {
        val mount = termuxDataMount
        val file = when {
            mount != null -> {
                val (logical, actual) = mount
                require(id.startsWith("$logical/"))
                actual.resolve(id.removePrefix("$logical/"))
            }
            termuxIds -> File(id)
            else -> volume.resolve(id.removePrefix("primary:"))
        }
        check(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        return if (mount != null) file else file.canonicalFile
    }

    private fun rows(files: List<File>, projection: Array<out String>?): Cursor {
        val columns = requireNotNull(projection)
        return MatrixCursor(columns).apply {
            for (item in files.filter(File::exists)) addRow(columns.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id(item)
                    Document.COLUMN_DISPLAY_NAME -> item.name
                    Document.COLUMN_MIME_TYPE -> if (item.isDirectory) Document.MIME_TYPE_DIR else "text/plain"
                    Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or
                        (if (item.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE)
                    Document.COLUMN_SIZE -> item.length()
                    Document.COLUMN_LAST_MODIFIED -> item.lastModified()
                    else -> null
                }
            }.toTypedArray())
        }
    }
}

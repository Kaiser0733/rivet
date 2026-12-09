package com.kaiser.rivet.browser

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

class BrowserUploadProvider : ContentProvider() {
    private val store get() = BrowserUploadStore.get(requireNotNull(context))
    override fun onCreate(): Boolean {
        store.cleanOrphans()
        return true
    }

    override fun getType(uri: Uri): String? = store.find(uri)?.upload?.mimeType

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Uploads are read-only")
        val record = store.find(uri) ?: throw FileNotFoundException("Upload expired")
        return ParcelFileDescriptor.open(record.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            val file = store.find(uri)?.upload ?: return@apply
            val row = newRow()
            columns.forEach { column -> row.add(when (column) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.size
                "mime_type" -> file.mimeType
                else -> null
            }) }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

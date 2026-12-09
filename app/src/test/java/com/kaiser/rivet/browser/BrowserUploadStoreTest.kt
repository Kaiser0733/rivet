package com.kaiser.rivet.browser

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.kaiser.rivet.workspace.SafWorkspace
import com.kaiser.rivet.workspace.TestDocumentsProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserUploadStoreTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun file(size: Long = 4L) = UploadSnapshot("data.csv", "data.csv", "text/csv", size, "digest")

    @Test fun accessStartsAtHandoffAndEndsEvenIfTheTimerRunsLate() {
        var clock = 2L
        var timer: (() -> Unit)? = null
        val store = BrowserUploadStore(File(app.cacheDir, "ttl"), "test", { clock }) { ms, task ->
            assertEquals(BrowserUploadStore.RETAIN_MS, ms)
            timer = task
        }
        store.prepareDirectory()
        val batch = store.reserve(listOf(file()))
        val record = batch.records.single()
        record.file.writeText("a,b\n")
        assertNull(store.find(record.upload.uri))
        store.retain(batch)
        store.finish(batch)
        assertEquals("a,b\n", store.find(record.upload.uri)!!.file.readText())
        clock += BrowserUploadStore.RETAIN_MS
        assertNull(store.find(record.upload.uri))
        timer!!.invoke()
        assertFalse(record.file.exists())
    }

    @Test fun aFullCacheRefusesNewDataWithoutEvictingAnOfferedFile() {
        val store = BrowserUploadStore(app.cacheDir, "test", { 10L }) { _, _ -> }
        val offered = store.reserve(listOf(file(MAX_BROWSER_UPLOAD_BYTES)))
        store.retain(offered)
        val staging = store.reserve(listOf(file(MAX_BROWSER_UPLOAD_BYTES)))
        assertEquals("browser_upload_cache_full", (runCatching { store.reserve(listOf(file())) }
            .exceptionOrNull() as? BrowserFailure)?.code)
        assertNotNull(store.find(offered.records.single().upload.uri))
        store.finish(staging)
        store.finish(store.reserve(listOf(file())))
    }

    @Test fun discardedOrUnrecordedUrisCannotOpenTheCache() {
        val root = File(app.cacheDir, "orphan")
        val store = BrowserUploadStore(root, "test", { 0L }) { _, task -> task() }
        store.prepareDirectory()
        val batch = store.reserve(listOf(file()))
        val record = batch.records.single()
        record.file.writeText("a,b\n")
        val stale = File(root, "orphan").apply { writeText("old process") }
        store.cleanOrphans()
        assertFalse(stale.exists())
        assertTrue(record.file.exists())
        store.finish(batch)
        assertFalse(record.file.exists())
        assertNull(store.find(record.upload.uri))
    }

    @Test fun theProviderReportsTheReviewedMimeNameAndSizeAndOnlyOpensForRead() {
        val info = ProviderInfo().apply { authority = "${app.packageName}.browser-uploads"; exported = false }
        val provider = Robolectric.buildContentProvider(BrowserUploadProvider::class.java).create(info).get()
        val store = BrowserUploadStore.get(app)
        store.prepareDirectory()
        val batch = store.reserve(listOf(file()))
        val record = batch.records.single()
        val uri = record.upload.uri
        record.file.writeBytes(byteArrayOf(0, 1, 2, 3))
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri, "r") }
        store.retain(batch)
        store.finish(batch)
        assertEquals("text/csv", provider.getType(uri))
        provider.query(uri, null, null, null, null).use {
            assertTrue(it.moveToFirst())
            assertEquals("data.csv", it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(4L, it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri, "r")).use {
            assertArrayEquals(byteArrayOf(0, 1, 2, 3), it.readBytes())
        }
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri, "rw") }
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri.buildUpon().appendPath("other").build(), "r") }
    }

    @Test fun workspaceUploadsUseTheReadGrantAndCountBinaryBytesWhenSizeIsUnknown() = runBlocking {
        val tree = DocumentsContract.buildTreeDocumentUri("test.upload.docs", "root")
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        val real = File(app.cacheDir, "fixture.png").apply { writeBytes(byteArrayOf(0, 0, 1, -1)) }
        provider.nodes["picture"] = TestDocumentsProvider.Node("image.png", "root", false, real)
        provider.binaryMimeByExtension = true
        provider.reportMetadata = false
        val resolver = app.contentResolver
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val files = BrowserUploadSource(SafWorkspace(resolver, tree), null)
        val output = ByteArrayOutputStream()
        val snapshot = files.read("image.png", output, 4)
        assertEquals("image/png", snapshot.mime)
        assertEquals("image.png", snapshot.name)
        assertEquals(4L, snapshot.size)
        assertArrayEquals(real.readBytes(), output.toByteArray())
        assertEquals("browser_upload_limit", (runCatching { files.read("image.png", null, 3) }
            .exceptionOrNull() as? BrowserFailure)?.code)
        resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals("browser_upload_source", (runCatching { files.read("image.png", null, 10) }
            .exceptionOrNull() as? BrowserFailure)?.code)
    }
}

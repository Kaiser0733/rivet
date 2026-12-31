package com.kaiser.rivet.workspace

import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.DocumentsContract
import com.kaiser.rivet.agent.projectImageRead
import com.kaiser.rivet.provider.VisionSupport
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, sdk = [28])
class ProjectImageReadSubfolderTest {
    private lateinit var provider: TestDocumentsProvider
    private lateinit var workspace: SafWorkspace
    private val tree = DocumentsContract.buildTreeDocumentUri("com.kaiser.rivet.testdocs", "root")
    private val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Before fun setup() {
        val info = ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(info).get()
        provider.binaryMimeByExtension = true
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        resolver.takePersistableUriPermission(tree, grantFlags)
        workspace = SafWorkspace(resolver, tree)
    }

    private fun png(width: Int = 8, height: Int = 8): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(32, 96, 160))
        return try {
            ByteArrayOutputStream().also {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun writeFile(path: String, bytes: ByteArray) {
        val parent = path.substringBeforeLast('/')
        if (parent.isNotEmpty()) workspace.createDirectory(WorkspacePath.parse(parent))
        workspace.createFile(WorkspacePath.parse(path))
        val node = provider.nodes.values.first { it.name == path.substringAfterLast('/') }
        node.bytes.writeBytes(bytes)
    }

    @Test fun pngInTmpSubfolderReadsFromRootAndDotSlashPath() = runBlocking {
        writeFile("_tmp/scene.png", png())
        val cache = File(RuntimeEnvironment.getApplication().cacheDir, "image-test-${System.nanoTime()}")
        try {
            val direct = projectImageRead(workspace, cache, VisionSupport.Supported, "_tmp/scene.png")
            assertTrue(direct.note, direct.isImage)
            assertNotNull(direct.input)
            assertTrue(File(direct.input!!.cachePath).isFile)
            val dotted = projectImageRead(workspace, cache, VisionSupport.Supported, "./_tmp/scene.png")
            assertTrue(dotted.note, dotted.isImage)
            assertNotNull(dotted.input)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun pngBytesWithoutImageMimeOrExtensionStillReadInTmpSubfolder() = runBlocking {
        writeFile("_tmp/capture", png())
        val cache = File(RuntimeEnvironment.getApplication().cacheDir, "image-test-${System.nanoTime()}")
        try {
            val result = projectImageRead(workspace, cache, VisionSupport.Supported, "_tmp/capture")
            assertTrue(result.note, result.isImage)
            assertNotNull(result.input)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun textFileInTmpSubfolderStaysNotAnImage() = runBlocking {
        writeFile("_tmp/notes.txt", "plain text".toByteArray())
        val cache = File(RuntimeEnvironment.getApplication().cacheDir, "image-test-${System.nanoTime()}")
        try {
            val result = projectImageRead(workspace, cache, VisionSupport.Supported, "_tmp/notes.txt")
            assertFalse(result.isImage)
            assertTrue(result.note.contains("not an image", ignoreCase = true))
        } finally {
            cache.deleteRecursively()
        }
    }
}

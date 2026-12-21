package com.kaiser.rivet.workspace

import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class WorkspaceFilePreviewImageJiTTest {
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

    private fun png(width: Int, height: Int): ByteArray {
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

    @Test fun inlineImageUsesDisplayEdgeWhilePreviewKeepsItsCap() = runBlocking {
        workspace.createFile(WorkspacePath.parse("big.png"))
        val node = provider.nodes.values.first { it.name == "big.png" }
        node.bytes.writeBytes(png(1280, 720))

        val inline = WorkspaceFilePreview.read(workspace, "big.png", displayEdge = 480)
        assertTrue(inline is FilePreviewResult.Image)
        val inlineBitmap = (inline as FilePreviewResult.Image).bitmap
        try {
            val edge = maxOf(inlineBitmap.width, inlineBitmap.height)
            assertTrue("inline edge $edge below the display target", edge >= 480)
            assertTrue("inline edge $edge exceeded the sample bound", edge <= 960)
            assertTrue("inline edge $edge kept the old preview cap", edge < 1280)
        } finally {
            inlineBitmap.recycle()
        }

        val preview = WorkspaceFilePreview.read(workspace, "big.png")
        assertTrue(preview is FilePreviewResult.Image)
        val previewBitmap = (preview as FilePreviewResult.Image).bitmap
        try {
            assertEquals(1280, maxOf(previewBitmap.width, previewBitmap.height))
        } finally {
            previewBitmap.recycle()
        }
    }
}

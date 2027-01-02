package com.kaiser.rivet.chat

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.MediaInput
import com.kaiser.rivet.provider.ImageAttachmentEncoder
import com.kaiser.rivet.provider.InputModality
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderMediaAttachments
import com.kaiser.rivet.provider.ProviderType
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class DurableMediaMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()

    @After fun restoreDefaultRoots() {
        DurableMediaPaths.configure(app)
    }

    private fun contextFor(cache: File, files: File): Context = object : ContextWrapper(app) {
        override fun getCacheDir(): File = cache
        override fun getFilesDir(): File = files
    }

    private fun writeFile(root: File, relative: String, bytes: ByteArray): File =
        File(root, relative).apply {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }

    private fun validPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return try {
            ByteArrayOutputStream().use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun awaitMigration(description: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            if (System.nanoTime() >= deadline) {
                throw AssertionError("Timed out waiting for migration: $description")
            }
            Thread.sleep(10)
        }
    }

    @Test fun interruptedPartialCopyDoesNotDiscardTheOnlyCompleteLegacyCopy() {
        val cacheDir = temp.newFolder("partial-cache")
        val filesDir = temp.newFolder("partial-files")

        val fullPng = validPngBytes(Color.RED)
        val truncatedPng = fullPng.copyOf(16)
        val legacyPhoto = writeFile(cacheDir, "shared-in/inbox/session-partial/photo.png", fullPng)
        val partialPhoto = writeFile(filesDir, "shared-in/inbox/session-partial/photo.png", truncatedPng)

        val fullFrame = ByteArray(4096) { (it * 13).toByte() }
        val legacyFrame = writeFile(cacheDir, "video-input/frame-partial.jpg", fullFrame)
        val zeroByteFrame = writeFile(filesDir, "video-input/frame-partial.jpg", ByteArray(0))

        // Clean siblings prove the per-file walk visited both directories even if migration runs off-main.
        val legacySharedSibling = writeFile(cacheDir, "shared-in/inbox/session-partial/clean.bin", "clean-shared".toByteArray())
        val durableSharedSibling = File(filesDir, "shared-in/inbox/session-partial/clean.bin")
        val legacyFrameSibling = writeFile(cacheDir, "video-input/frame-clean.jpg", "clean-frame".toByteArray())
        val durableFrameSibling = File(filesDir, "video-input/frame-clean.jpg")

        DurableMediaPaths.configure(contextFor(cacheDir, filesDir))

        awaitMigration("clean siblings migrated out of cacheDir") {
            durableSharedSibling.isFile && !legacySharedSibling.exists() &&
                durableFrameSibling.isFile && !legacyFrameSibling.exists()
        }

        assertTrue("Truncated target must not discard the complete legacy photo", legacyPhoto.isFile)
        assertArrayEquals(fullPng, legacyPhoto.readBytes())
        assertArrayEquals(truncatedPng, partialPhoto.readBytes())
        assertArrayEquals(fullPng, File(DurableMediaPaths.resolve(legacyPhoto.absolutePath)).readBytes())
        assertNotNull("Legacy photo must still decode after partial target collision",
            ImageAttachmentEncoder.encodeForWire(legacyPhoto.absolutePath))

        assertTrue("Zero-byte target must not discard the complete legacy video frame", legacyFrame.isFile)
        assertArrayEquals(fullFrame, legacyFrame.readBytes())
        assertEquals(0L, zeroByteFrame.length())
        assertArrayEquals(fullFrame, File(DurableMediaPaths.resolve(legacyFrame.absolutePath)).readBytes())
    }

    @Test fun existingDifferentSameNameTargetPreservesBothCopiesEvenWithEqualLength() {
        val cacheDir = temp.newFolder("collision-cache")
        val filesDir = temp.newFolder("collision-files")

        val legacyDocBytes = ByteArray(2048) { 0x1A }
        val durableDocBytes = ByteArray(2048) { 0x2B }
        val legacyDoc = writeFile(cacheDir, "shared-in/inbox/session-a/doc.pdf", legacyDocBytes)
        val durableDoc = writeFile(filesDir, "shared-in/inbox/session-a/doc.pdf", durableDocBytes)

        val legacyVisionBytes = validPngBytes(Color.BLUE)
        val durableVisionBytes = validPngBytes(Color.GREEN)
        val legacyVision = writeFile(cacheDir, "project-vision/same-hash", legacyVisionBytes)
        val durableVision = writeFile(filesDir, "project-vision/same-hash", durableVisionBytes)

        val legacyCleanDoc = writeFile(cacheDir, "shared-in/inbox/session-b/other.txt", "migrate-me".toByteArray())
        val durableCleanDoc = File(filesDir, "shared-in/inbox/session-b/other.txt")
        val legacyCleanVision = writeFile(cacheDir, "project-vision/clean-vision", "vision-ok".toByteArray())
        val durableCleanVision = File(filesDir, "project-vision/clean-vision")
        val unrelatedCache = writeFile(cacheDir, "unrelated-cache/keep.txt", "untouched".toByteArray())

        DurableMediaPaths.configure(contextFor(cacheDir, filesDir))

        awaitMigration("clean files migrated while collisions remain") {
            durableCleanDoc.isFile && !legacyCleanDoc.exists() &&
                durableCleanVision.isFile && !legacyCleanVision.exists()
        }

        assertArrayEquals("Existing durable doc must not be overwritten", durableDocBytes, durableDoc.readBytes())
        assertTrue("Same-length different legacy doc must remain recoverable", legacyDoc.isFile)
        assertArrayEquals(legacyDocBytes, legacyDoc.readBytes())
        assertArrayEquals(legacyDocBytes, File(DurableMediaPaths.resolve(legacyDoc.absolutePath)).readBytes())

        assertArrayEquals("Existing durable vision file must not be overwritten", durableVisionBytes, durableVision.readBytes())
        assertTrue("Colliding legacy project-vision copy must remain recoverable", legacyVision.isFile)
        assertArrayEquals(legacyVisionBytes, legacyVision.readBytes())
        assertArrayEquals(legacyVisionBytes, File(DurableMediaPaths.resolve(legacyVision.absolutePath)).readBytes())

        assertEquals(durableCleanDoc.absolutePath, DurableMediaPaths.resolve(legacyCleanDoc.absolutePath))
        assertEquals("migrate-me", durableCleanDoc.readText())
        assertEquals("vision-ok", durableCleanVision.readText())
        assertTrue("Unrelated cache files must not be touched", unrelatedCache.isFile)
        assertEquals("untouched", unrelatedCache.readText())
    }

    @Test fun directoryObstructionAtTargetPathPreservesLegacyCopy() {
        val cacheDir = temp.newFolder("dir-collision-cache")
        val filesDir = temp.newFolder("dir-collision-files")

        val payload = "complete-legacy-payload".toByteArray()
        val legacyFile = writeFile(cacheDir, "shared-in/inbox/session-dir/collision.bin", payload)
        val obstructingDir = File(filesDir, "shared-in/inbox/session-dir/collision.bin").apply { mkdirs() }
        val legacySibling = writeFile(cacheDir, "shared-in/inbox/session-dir/sibling.bin", "moved".toByteArray())
        val durableSibling = File(filesDir, "shared-in/inbox/session-dir/sibling.bin")

        DurableMediaPaths.configure(contextFor(cacheDir, filesDir))

        awaitMigration("clean sibling migrated beside directory obstruction") {
            durableSibling.isFile && !legacySibling.exists()
        }

        assertTrue("Directory obstruction must remain intact", obstructingDir.isDirectory)
        assertTrue("Legacy file colliding with target directory must not be deleted", legacyFile.isFile)
        assertArrayEquals(payload, legacyFile.readBytes())
        assertEquals(legacyFile.absolutePath, DurableMediaPaths.resolve(legacyFile.absolutePath))
    }

    @Test fun verifiedIdenticalTargetRetiresLegacyCopyAndResolvesToDurablePath() {
        val cacheDir = temp.newFolder("identical-cache")
        val filesDir = temp.newFolder("identical-files")

        val pdfBytes = "%PDF-1.7\nexact-verified-content\n".toByteArray()
        val legacyPdf = writeFile(cacheDir, "shared-in/inbox/session-ok/spec.pdf", pdfBytes)
        val durablePdf = writeFile(filesDir, "shared-in/inbox/session-ok/spec.pdf", pdfBytes)
        val legacySibling = writeFile(cacheDir, "shared-in/inbox/session-ok/sibling.bin", "done".toByteArray())
        val durableSibling = File(filesDir, "shared-in/inbox/session-ok/sibling.bin")

        DurableMediaPaths.configure(contextFor(cacheDir, filesDir))

        awaitMigration("verified duplicate retired after atomic publish") {
            durableSibling.isFile && !legacySibling.exists() && !legacyPdf.exists()
        }

        assertTrue(durablePdf.isFile)
        assertArrayEquals(pdfBytes, durablePdf.readBytes())
        assertFalse(legacyPdf.exists())
        assertEquals(durablePdf.absolutePath, DurableMediaPaths.resolve(legacyPdf.absolutePath))
        assertTrue(DurableMediaPaths.isFile(legacyPdf.absolutePath))

        val config = ProviderConfig("gemini", ProviderType.Gemini, "Gemini", "https://example.invalid", "gemini-2.5-pro")
        val media = MediaInput(InputModality.Pdf, legacyPdf.absolutePath, "application/pdf")
        val prepared = ProviderMediaAttachments.prepare(
            listOf(AgentMessage.user("Check spec").copy(mediaInputs = listOf(media))),
            config,
            config.model,
        )
        val encoded = prepared.payloads[media]
        assertNotNull("Legacy media path must resolve to durable file for wire preparation", encoded)
        assertArrayEquals(pdfBytes, Base64.getDecoder().decode(encoded))
    }
}

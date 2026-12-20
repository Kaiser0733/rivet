package com.kaiser.rivet.ui.chat

import android.graphics.Bitmap
import android.graphics.Color
import com.kaiser.rivet.workspace.FilePreviewResult
import com.kaiser.rivet.workspace.cappedImageSampleSize
import com.kaiser.rivet.workspace.displayImageSampleSize
import com.kaiser.rivet.workspace.inlineImageSampleSize
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class InlineChatImageDecodeJiTTest {
    @Test fun inlineDecodeTargetFollowsDisplayDensity() {
        assertEquals(480, inlineImageDecodeEdge(1.5f))
        assertEquals(960, inlineImageDecodeEdge(3f))
        assertEquals(1280, inlineImageDecodeEdge(5f))
        assertEquals(1, inlineImageDecodeEdge(0f))
    }

    @Test fun displaySampleNeverDropsBelowTheSlotPixels() {
        for ((source, display) in listOf(1280 to 480, 3000 to 480, 1800 to 480, 1279 to 480, 300 to 480)) {
            val sample = displayImageSampleSize(source, display)
            val decoded = source / sample
            assertTrue("$source at $display decoded $decoded", decoded >= minOf(source, display))
            assertTrue("$source at $display oversampled $decoded", decoded < display * 2 || sample == 1)
        }
    }

    @Test fun displaySampleLowersTheOldPreviewCapAndNeverUndershootsHighDensity() {
        assertEquals(640, 1280 / displayImageSampleSize(1280, inlineImageDecodeEdge(1.5f)))
        assertEquals(640, 1280 / displayImageSampleSize(1280, inlineImageDecodeEdge(2f)))
        assertEquals(1280, 1280 / displayImageSampleSize(1280, inlineImageDecodeEdge(3f)))
    }

    @Test fun cappedSampleStillMatchesTheOldPreviewLimit() {
        assertEquals(1, cappedImageSampleSize(1280, 1536))
        assertEquals(2, cappedImageSampleSize(3000, 1600))
        assertEquals(8, cappedImageSampleSize(1280, 256))
    }

    @Test fun inlineSampleNeverDecodesMoreThanTheOldCap() {
        val sources = listOf(640, 800, 1280, 1290, 1800, 2000, 2560, 3000, 3840, 4000, 5120)
        for (density in listOf(1f, 1.5f, 2f, 2.5f, 3f, 3.5f, 4f)) {
            val target = inlineImageDecodeEdge(density)
            for (source in sources) {
                val old = cappedImageSampleSize(source, 1280)
                val sample = inlineImageSampleSize(source, target, 1280)
                assertTrue("$source at $density: $sample < $old", sample >= old)
                if (sample > old) {
                    val decoded = source / sample
                    assertTrue("$source at $density: $decoded < $target", decoded >= target)
                }
            }
        }
    }

    @Test fun appImageDecodeUsesTheInlineTarget() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "inline-${System.nanoTime()}.png")
        val source = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.rgb(32, 96, 160))
        FileOutputStream(file).use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        source.recycle()
        try {
            val result = loadInlineChatImage(app, file.path, density = 1.5f)
            assertTrue(result is FilePreviewResult.Image)
            val bitmap = (result as FilePreviewResult.Image).bitmap
            try {
                val edge = maxOf(bitmap.width, bitmap.height)
                assertTrue("decoded edge $edge below display slot", edge >= 480)
                assertTrue("decoded edge $edge above the 2x sample bound", edge <= 960)
                assertTrue("decoded edge $edge kept the old 1280 preview cap", edge < 1280)
            } finally {
                bitmap.recycle()
            }
        } finally {
            file.delete()
        }
    }
}

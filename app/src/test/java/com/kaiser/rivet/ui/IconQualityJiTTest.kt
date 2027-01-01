package com.kaiser.rivet.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.File
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class IconQualityJiTTest {
    private fun find(vararg paths: String): File =
        paths.map(::File).firstOrNull { it.isFile }
            ?: error("Missing asset: ${paths.joinToString()}")

    private data class Art(
        val width: Int,
        val height: Int,
        val maxRadius: Double,
        val visible: Int,
        val opaque: Int,
        val black: Int,
        val teal: Int,
        val white: Int,
        val red: Int,
        val cornerAlpha: Int,
    )

    private fun inspect(file: File): Art {
        val decoded = BitmapFactory.decodeFile(file.path)
        assertNotNull("${file.path} failed to decode", decoded)
        val bitmap: Bitmap = decoded!!
        val cx = (bitmap.width - 1) / 2.0
        val cy = (bitmap.height - 1) / 2.0
        var maxR = 0.0
        var visible = 0
        var opaque = 0
        var black = 0
        var teal = 0
        var white = 0
        var red = 0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            val p = bitmap.getPixel(x, y)
            val alpha = Color.alpha(p)
            if (alpha <= 8) continue
            visible++
            maxR = maxOf(maxR, hypot(x - cx, y - cy))
            if (alpha <= 200) continue
            opaque++
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            if (r < 40 && g < 40 && b < 40) black++
            if (r < 40 && g in 60..130 && b in 70..145) teal++
            if (r > 220 && g > 220 && b > 220) white++
            if (r - g > 60 && r > 90) red++
        }
        return Art(
            bitmap.width, bitmap.height, maxR / bitmap.width, visible, opaque,
            black, teal, white, red,
            Color.alpha(bitmap.getPixel(0, 0)),
        )
    }

    private fun checkAdaptive(file: File, label: String) {
        val art = inspect(file)
        assertTrue("$label must be >= 1024px (got ${art.width}x${art.height})",
            art.width >= 1024 && art.height >= 1024)
        assertTrue("$label underfills the safe circle: ${art.maxRadius}", art.maxRadius >= 0.28)
        assertTrue("$label exceeds safe circle: ${art.maxRadius}", art.maxRadius <= 0.306)
        assertEquals("$label must keep a transparent outer field", 0, art.cornerAlpha)
        assertEquals("$label still has old white line art", 0, art.white)
        assertEquals("$label still has old red earring art", 0, art.red)
        assertEquals("$label foreground must be black ink only", 0, art.teal)
        assertEquals("$label foreground must be pure black script r", art.opaque, art.black)
        val coverage = art.opaque.toDouble() / (art.width * art.height)
        assertTrue("$label script r too thin: $coverage", coverage >= 0.06)
        assertTrue("$label script r too heavy: $coverage", coverage <= 0.13)
    }

    private fun checkTile(file: File, label: String, circle: Boolean) {
        val art = inspect(file)
        assertEquals("$label corners must be transparent", 0, art.cornerAlpha)
        assertEquals("$label still contains old white girl art", 0, art.white)
        assertEquals("$label still contains old red earring art", 0, art.red)
        val total = art.width * art.height
        assertTrue("$label lost the teal tile", art.teal.toDouble() / total >= 0.40)
        assertTrue("$label missing the script r", art.black.toDouble() / total >= 0.04)
        val visible = art.opaque.toDouble() / total
        if (circle) {
            assertTrue("$label should be circular", visible in 0.55..0.85)
        } else {
            assertTrue("$label should be the rounded teal tile", visible >= 0.85)
        }
    }

    @Test fun bothAppsShipSuperHighResAdaptiveForegrounds() {
        checkAdaptive(
            find("src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png",
                "app/src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png"),
            "rivet adaptive foreground",
        )
        checkAdaptive(
            find("../rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png",
                "rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png"),
            "browser adaptive foreground",
        )
    }

    @Test fun launcherArtKeepsBoldLineworkAndFullColourForSmallSizes() {
        checkTile(
            find("src/main/res/mipmap-xxxhdpi/ic_launcher.png",
                "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"),
            "rivet square tile", circle = false,
        )
        checkTile(
            find("src/main/res/mipmap-xxxhdpi/ic_launcher_round.png",
                "app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png"),
            "rivet round tile", circle = true,
        )
        checkTile(
            find("../rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher.png",
                "rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher.png"),
            "browser square tile", circle = false,
        )
        checkTile(
            find("../rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher_round.png",
                "rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher_round.png"),
            "browser round tile", circle = true,
        )
    }
}

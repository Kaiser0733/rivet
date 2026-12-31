package com.kaiser.rivet.ui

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

    private fun checkAdaptive(file: File, label: String) {
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertNotNull("$label failed to decode", bitmap)
        assertTrue("$label must be >= 864px (got ${bitmap.width}x${bitmap.height})",
            bitmap.width >= 864 && bitmap.height >= 864)
        val cx = (bitmap.width - 1) / 2.0
        val cy = (bitmap.height - 1) / 2.0
        var minX = bitmap.width
        var maxX = -1
        var minY = bitmap.height
        var maxY = -1
        var maxR = 0.0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (Color.alpha(bitmap.getPixel(x, y)) <= 8) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            maxR = maxOf(maxR, hypot(x - cx, y - cy))
        }
        assertEquals("$label horizontal center", cx, (minX + maxX) / 2.0, 1.5)
        assertEquals("$label vertical center", cy, (minY + maxY) / 2.0, 1.5)
        assertTrue("$label exceeds safe circle: ${maxR / bitmap.width}",
            maxR / bitmap.width <= 0.306)
    }

    private fun inkStats(file: File): Triple<Double, Int, Int> {
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertNotNull("${file.path} failed to decode", bitmap)
        var opaque = 0
        var white = 0
        var red = 0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            val p = bitmap.getPixel(x, y)
            if (Color.alpha(p) <= 200) continue
            opaque++
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            if (r > 220 && g > 220 && b > 220) white++
            if (r - g > 60 && r > 90) red++
        }
        assertTrue("${file.path} has no opaque pixels", opaque > 0)
        return Triple(white.toDouble() / opaque, opaque, red)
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
        val rivet = find(
            "src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png",
            "app/src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png",
        )
        val browser = find(
            "../rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png",
            "rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png",
        )
        val (rivetInk, _, rivetRed) = inkStats(rivet)
        assertTrue("rivet linework too thin for launcher size: $rivetInk", rivetInk >= 0.255)
        assertTrue("rivet earring colour lost: $rivetRed red pixels", rivetRed >= 180)
        val (browserInk, _, browserRed) = inkStats(browser)
        assertTrue("browser linework too thin for launcher size: $browserInk", browserInk >= 0.16)
        assertTrue("browser earring colour lost: $browserRed red pixels", browserRed >= 120)
    }
}

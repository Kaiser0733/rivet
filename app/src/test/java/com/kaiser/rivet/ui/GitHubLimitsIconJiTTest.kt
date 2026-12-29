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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class GitHubLimitsIconJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun assertCenteredInSafeZone(icon: Bitmap, label: String) {
        val width = icon.width
        val height = icon.height
        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1
        var maxRadius = 0.0
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        for (y in 0 until height) for (x in 0 until width) {
            if (Color.alpha(icon.getPixel(x, y)) <= 8) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            maxRadius = maxOf(maxRadius, hypot(x - cx, y - cy))
        }
        assertTrue("$label has no visible pixels", maxX >= minX && maxY >= minY)
        assertEquals("$label is not centered horizontally", cx, (minX + maxX) / 2.0, 1.5)
        assertEquals("$label is not centered vertically", cy, (minY + maxY) / 2.0, 1.5)
        assertTrue("$label leaves the adaptive safe circle: ${maxRadius / width}",
            maxRadius / width <= 0.306)
    }

    @Test fun adaptiveForegroundIsHighResolutionAndInsideTheSafeZone() {
        val id = app.resources.getIdentifier("ic_launcher_adaptive_foreground", "drawable", app.packageName)
        assertTrue("adaptive foreground resource missing", id != 0)
        val icon = BitmapFactory.decodeStream(app.resources.openRawResource(id))
        assertNotNull(icon)
        assertTrue("low resolution ${icon.width}x${icon.height}", icon.width >= 432 && icon.height >= 432)
        assertCenteredInSafeZone(icon, "main adaptive foreground")
    }

    @Test fun browserAdaptiveForegroundMatchesTheSameSafeZone() {
        val file = listOf(
            File("../rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png"),
            File("rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png"),
        ).firstOrNull { it.isFile }
        assertTrue("browser adaptive foreground missing", file != null)
        val icon = BitmapFactory.decodeFile(file!!.path)
        assertNotNull(icon)
        assertTrue("low resolution ${icon.width}x${icon.height}", icon.width >= 432 && icon.height >= 432)
        assertCenteredInSafeZone(icon, "browser adaptive foreground")
    }

    @Test fun notificationIconAndHqMonochromeExist() {
        val notification = app.resources.getIdentifier("ic_rivet_notification", "drawable", app.packageName)
        val monochrome = app.resources.getIdentifier("ic_launcher_monochrome", "drawable", app.packageName)
        assertTrue("notification small icon missing", notification != 0)
        assertTrue("monochrome layer missing", monochrome != 0)
        val monoBmp = BitmapFactory.decodeStream(app.resources.openRawResource(monochrome))
        assertNotNull(monoBmp)
        assertTrue("low resolution ${monoBmp.width}x${monoBmp.height}", monoBmp.width >= 864 && monoBmp.height >= 864)
        assertCenteredInSafeZone(monoBmp, "main monochrome")
    }
}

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
        var visible = 0
        var opaque = 0
        var white = 0
        var red = 0
        var maxRadius = 0.0
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        for (y in 0 until height) for (x in 0 until width) {
            val p = icon.getPixel(x, y)
            val alpha = Color.alpha(p)
            if (alpha <= 8) continue
            visible++
            maxRadius = maxOf(maxRadius, hypot(x - cx, y - cy))
            if (alpha <= 200) continue
            opaque++
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            if (r > 220 && g > 220 && b > 220) white++
            if (r - g > 60 && r > 90) red++
        }
        assertTrue("$label has no visible pixels", visible > 0)
        assertTrue("$label underfills the adaptive safe circle: ${maxRadius / width}",
            maxRadius / width >= 0.28)
        assertTrue("$label leaves the adaptive safe circle: ${maxRadius / width}",
            maxRadius / width <= 0.306)
        assertEquals("$label still has old white line art", 0, white)
        assertEquals("$label still has old red earring art", 0, red)
        assertTrue("$label must stay mostly opaque ink", opaque >= visible * 0.5)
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

    @Test fun notificationIconExistsWithoutGreyLauncherMonochrome() {
        val notification = app.resources.getIdentifier("ic_rivet_notification", "drawable", app.packageName)
        val monochrome = app.resources.getIdentifier("ic_launcher_monochrome", "drawable", app.packageName)
        assertTrue("notification small icon missing", notification != 0)
        assertEquals("launcher monochrome drawable must be gone so One UI keeps colour", 0, monochrome)
    }
}

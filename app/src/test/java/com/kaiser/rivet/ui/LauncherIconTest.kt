package com.kaiser.rivet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconTest {
    private fun file(vararg paths: String): File =
        paths.map(::File).firstOrNull { it.isFile } ?: File(paths.first())

    private fun mainResource(path: String): File =
        file("src/main/res/$path", "app/src/main/res/$path")

    private fun browserResource(path: String): File =
        file("../rivet-browser/app/src/main/res/$path", "rivet-browser/app/src/main/res/$path")

    private fun browserSource(path: String): File =
        file("../rivet-browser/$path", "rivet-browser/$path")

    @Test fun launchersStayFullColourWithoutMonochromeLayer() {
        val launchers = listOf(
            mainResource("mipmap-anydpi-v26/ic_launcher.xml"),
            mainResource("mipmap-anydpi-v26/ic_launcher_round.xml"),
            browserResource("mipmap-anydpi-v26/browser_launcher.xml"),
            browserResource("mipmap-anydpi-v26/browser_launcher_round.xml"),
        )
        for (icon in launchers) {
            val xml = icon.readText()
            assertTrue("${icon.path} must keep a foreground", xml.contains("<foreground"))
            assertTrue("${icon.path} must keep a background", xml.contains("<background"))
            assertFalse("${icon.path} must not opt into One UI grey themed icons", xml.contains("<monochrome"))
        }
        assertFalse(mainResource("drawable/ic_launcher_monochrome.xml").exists())
        assertFalse(mainResource("drawable-nodpi/ic_launcher_monochrome.png").exists())
    }

    @Test fun bothAppsUseTheTealScriptRLogo() {
        assertTrue(mainResource("drawable/ic_launcher_background.xml").readText().contains("#005968"))
        assertFalse(mainResource("drawable/ic_launcher_background.xml").readText().contains("#000000"))
        assertTrue(browserResource("drawable/browser_background.xml").readText().contains("#005968"))
        assertFalse(browserResource("drawable/browser_background.xml").readText().contains("#FFFFFF"))
        assertTrue(mainResource("drawable-nodpi/ic_launcher_adaptive_foreground.png").isFile)
        assertTrue(browserResource("drawable-nodpi/browser_launcher_foreground.png").isFile)
        assertTrue(mainResource("drawable-nodpi/rivet_logo.png").isFile)
        assertTrue(browserResource("drawable-nodpi/browser_logo.png").isFile)
        assertTrue(mainResource("drawable/ic_rivet_notification.xml").readText()
            .contains("Rivet script r notification small icon silhouette."))
        assertFalse(mainResource("drawable-nodpi/ic_launcher_foreground.png").exists())
        assertFalse(browserResource("drawable-nodpi/browser_portrait.png").exists())
        assertFalse(browserResource("drawable-nodpi/browser_monochrome.png").exists())
        assertFalse(browserResource("drawable/browser_badge.xml").exists())
        val screen = file(
            "src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt",
            "app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt",
        ).readText()
        assertTrue(screen.contains("R.drawable.rivet_logo"))
        assertFalse(screen.contains("R.drawable.ic_launcher_foreground"))
        val style = browserSource(
            "app/src/main/java/com/kaiser/rivet/browser/companion/BrowserStyle.kt",
        ).readText()
        assertTrue(style.contains("R.drawable.browser_logo"))
        assertFalse(style.contains("R.drawable.browser_portrait"))
    }

    @Test fun browserNotificationBitmapRemainsForNotificationOnly() {
        val service = file(
            "src/main/java/com/kaiser/rivet/runtime/PersistentProcessService.kt",
            "app/src/main/java/com/kaiser/rivet/runtime/PersistentProcessService.kt",
        )
        assertTrue(service.readText().contains("R.drawable.ic_rivet_notification"))
        val warm = browserSource("app/src/main/java/com/kaiser/rivet/browser/companion/BrowserWarmService.kt")
        assertTrue(warm.readText().contains("R.drawable.browser_notification"))
        assertFalse(warm.readText().contains("R.drawable.browser_monochrome"))
        assertFalse(browserResource("drawable/browser_monochrome.xml").exists())
        assertTrue(browserResource("drawable-nodpi/browser_notification.png").isFile)
    }
}

package com.kaiser.rivet.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The page-touch callback is wired through the host-content seam. Real WebView
 * IME ownership is device-only; this locks the callback wiring that caused the
 * regression.
 */
class BrowserPageKeyboardWiringTest {
    @Test fun pageTouchUsesTheClearOnlyCallback() {
        val source = listOf(
            File("src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt"),
            File("app/src/main/java/com/kaiser/rivet/ui/browser/BrowserScreen.kt"),
        ).first { it.isFile }.readText()
        val wiring = source.lineSequence().first { it.contains("hostContent(Modifier.fillMaxSize(),") }
        assertFalse("page touches must not use the URL field's hide-keyboard callback: $wiring",
            wiring.contains("clearUrlFocus"))
    }
}

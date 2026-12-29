package com.kaiser.rivet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconTest {
    private fun file(path: String): File = listOf(File(path), File("app/$path")).firstOrNull { it.isFile } ?: File(path)

    @Test fun rivetLauncherUsesHqMonochromePngInsteadOfLegacyVector() {
        for (name in listOf("ic_launcher", "ic_launcher_round")) {
            val xml = file("src/main/res/mipmap-anydpi-v26/$name.xml").readText()
            assertTrue("$name must reference ic_launcher_monochrome", xml.contains("@drawable/ic_launcher_monochrome"))
        }
        assertFalse(file("src/main/res/drawable/ic_launcher_monochrome.xml").exists())
        assertTrue(file("src/main/res/drawable-nodpi/ic_launcher_monochrome.png").isFile)
    }
}

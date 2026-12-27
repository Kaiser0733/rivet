package com.kaiser.rivet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Test

class LauncherIconTest {
    private fun file(path: String): File = listOf(File(path), File("app/$path")).firstOrNull { it.isFile } ?: File(path)

    @Test fun rivetLauncherUsesTheFullColourIconInsteadOfTheGreyMonochromeLayer() {
        for (name in listOf("ic_launcher", "ic_launcher_round")) {
            val xml = file("src/main/res/mipmap-anydpi-v26/$name.xml").readText()
            assertFalse("$name must not opt into the washed-out monochrome layer", xml.contains("<monochrome"))
        }
        assertFalse(file("src/main/res/drawable/ic_launcher_monochrome.xml").exists())
    }
}

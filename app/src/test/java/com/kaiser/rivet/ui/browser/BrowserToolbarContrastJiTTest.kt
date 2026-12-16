package com.kaiser.rivet.ui.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.ui.RivetTheme
import com.kaiser.rivet.ui.RivetThemeMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-port-night-mdpi")
class BrowserToolbarContrastJiTTest {
    @get:Rule val compose = createComposeRule()

    @Test fun externalBrowserIconUsesDarkThemeInkWithoutASurfaceAncestor() {
        lateinit var view: View
        var ink = 0
        val url = "https://example.org/"
        compose.setContent {
            val root = LocalView.current
            RivetTheme(RivetThemeMode.Dark) {
                val themeInk = MaterialTheme.colorScheme.onSurface.toArgb()
                SideEffect { view = root; ink = themeInk }
                Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surface)) {
                    OpenInBrowserButton(url, iconOnly = true) { url }
                }
            }
        }
        compose.onNodeWithContentDescription("Open in my browser").assertIsDisplayed()
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val colors = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(colors, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue("The icon must use the foreground color on the dark background", colors.count { it == ink } >= 4)
        }
    }
}

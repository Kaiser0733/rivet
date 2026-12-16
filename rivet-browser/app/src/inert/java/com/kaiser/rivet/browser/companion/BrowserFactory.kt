package com.kaiser.rivet.browser.companion

import android.content.Context
import com.kaiser.rivet.browser.companion.engine.ManualBrowserPort
import com.kaiser.rivet.browser.companion.engine.UnavailableBrowser

internal const val BROWSER_BRIDGE = false

internal fun createBrowser(@Suppress("UNUSED_PARAMETER") context: Context): BrowserSurface =
    object : BrowserSurface, ManualBrowserPort by UnavailableBrowser {}

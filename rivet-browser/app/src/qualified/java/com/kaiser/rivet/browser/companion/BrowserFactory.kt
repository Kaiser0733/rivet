package com.kaiser.rivet.browser.companion

import android.content.Context
import com.kaiser.rivet.browser.companion.engine.GeckoBrowserEngine

internal const val BROWSER_BRIDGE = true

internal fun createBrowser(context: Context): BrowserSurface = GeckoBrowserEngine(context)

package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.companion.engine.UnavailableBrowser

// Not registered or launchable until an actual renderer and the privacy gates qualify.
internal class BrowserActivity : Activity() {
    private val browser = ManualBrowser(BrowserControl(), UnavailableBrowser)
    private val idleCheck = Runnable { browser.checkIdle() }
    private lateinit var chrome: BrowserChrome

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        chrome = BrowserChrome(this, browser)
        chrome.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) {
            chrome.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        setContentView(chrome)
        browser.changed = {
            chrome.render()
            chrome.removeCallbacks(idleCheck)
            browser.remaining()?.let { chrome.postDelayed(idleCheck, it) }
        }
    }

    override fun onStart() {
        super.onStart()
        browser.activity(true)
    }

    override fun onStop() {
        browser.activity(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) browser.off(pressure = true)
    }

    @Deprecated("No history dispatch from watch mode")
    override fun onBackPressed() {
        if (!chrome.back()) finish()
    }

    override fun onDestroy() {
        chrome.removeCallbacks(idleCheck)
        browser.changed = {}
        super.onDestroy()
    }
}

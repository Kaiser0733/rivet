package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager

internal class BrowserActivity : Activity() {
    private lateinit var chrome: BrowserChrome

    private fun viewUrl(intent: Intent?): String? =
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        val requestedUrl = viewUrl(intent)
        // A launcher is not a command channel. Never restore Android's saved view hierarchy.
        intent = Intent()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        chrome = BrowserProcess.open(this)
        BrowserWarm.start(this)
        chrome.isSaveFromParentEnabled = false
        chrome.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) {
            chrome.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (Build.VERSION.SDK_INT >= 35) {
            // Keep MediaProjection separate from a local hardware screenshot.
            chrome.contentSensitivity = View.CONTENT_SENSITIVITY_SENSITIVE
        }
        if (Build.VERSION.SDK_INT >= 30) {
            chrome.setOnApplyWindowInsetsListener { view, insets ->
                chrome.keyboard(insets.isVisible(WindowInsets.Type.ime()))
                if (Build.VERSION.SDK_INT >= 35) {
                    val mask = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
                    val safe = insets.getInsets(mask)
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                    WindowInsets.CONSUMED
                } else view.onApplyWindowInsets(insets)
            }
        } else {
            val frame = Rect()
            chrome.viewTreeObserver.addOnGlobalLayoutListener {
                chrome.getWindowVisibleDisplayFrame(frame)
                chrome.keyboard(chrome.rootView.height - frame.bottom > 100 * resources.displayMetrics.density)
            }
        }
        setContentView(chrome)
        if (requestedUrl != null) chrome.requestUrl(requestedUrl)
    }

    override fun onNewIntent(intent: Intent) {
        val requestedUrl = viewUrl(intent)
        super.onNewIntent(Intent())
        if (requestedUrl != null) chrome.requestUrl(requestedUrl)
    }

    override fun onStart() {
        super.onStart()
        BrowserProcess.visible(chrome, true)
        chrome.openPendingUrl()
    }

    override fun onResume() {
        super.onResume()
        chrome.resumed(true)
    }

    override fun onPause() {
        chrome.resumed(false)
        super.onPause()
    }

    override fun onStop() {
        BrowserProcess.visible(chrome, false)
        super.onStop()
    }

    @Deprecated("No history dispatch from watch mode")
    override fun onBackPressed() {
        if (!chrome.back()) moveTaskToBack(true)
    }

    @Deprecated("Manual document picker only")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode == RESULT_OK) BrowserProcess.result(chrome, requestCode, data)
        else BrowserProcess.result(chrome, requestCode, null)
    }

    override fun onDestroy() {
        BrowserProcess.detach(chrome)
        super.onDestroy()
    }
}

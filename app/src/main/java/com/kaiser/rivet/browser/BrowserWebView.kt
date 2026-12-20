package com.kaiser.rivet.browser

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

/** WebView used by the built-in browser, including the activity-free wake host. */
internal class BrowserWebView(context: Context) : WebView(context) {
    var onHumanInput: ((WebView) -> Unit)? = null

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? =
        super.onCreateInputConnection(outAttrs)?.also { onHumanInput?.invoke(this) }

    override fun autofill(values: android.util.SparseArray<android.view.autofill.AutofillValue>) {
        onHumanInput?.invoke(this)
        super.autofill(values)
    }
}

/** A themed, display-bound context so a WebView can be created without an Activity. */
internal fun headlessWebViewContext(base: Context): Context {
    val windowManager = base.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    val display = windowManager?.defaultDisplay
    val visual = if (display != null) base.createDisplayContext(display) else base
    return ContextThemeWrapper(visual, com.kaiser.rivet.R.style.Theme_Rivet)
}

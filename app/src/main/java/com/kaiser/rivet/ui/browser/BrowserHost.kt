package com.kaiser.rivet.ui.browser

import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.kaiser.rivet.browser.BrowserSession

private class HeldWebView {
    var view: WebView? = null
}

/**
 * The only WebView in the app. Composition removes the view before release; only
 * then does the host stop and destroy it, and only then does the session clear the
 * renderer card/visibility state.
 */
@Composable
fun BrowserHost(
    session: BrowserSession,
    modifier: Modifier = Modifier,
) {
    val state by session.state.collectAsState()
    if (!state.rendererVisible || state.teardownRequested) return
    key(session, state.rendererGeneration) {
        BrowserFilePicker(session)
        val held = remember { HeldWebView() }
        AndroidView(
            factory = { context ->
                val frame = FrameLayout(context)
                try {
                    val web = WebView(context)
                    held.view = web
                    web.setOnTouchListener { view, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN && !view.hasFocus()) {
                            view.requestFocus()
                        }
                        false
                    }
                    frame.addView(web, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    session.attach(web)
                } catch (failure: RuntimeException) {
                    android.util.Log.w("BrowserHost", "WebView startup failed", failure)
                    session.rendererStartFailed(failure)
                } catch (failure: OutOfMemoryError) {
                    android.util.Log.w("BrowserHost", "WebView startup ran out of memory", failure)
                    session.rendererStartFailed(failure)
                }
                frame
            },
            modifier = modifier,
            onRelease = { frame ->
                val web = held.view ?: (0 until frame.childCount)
                    .map { frame.getChildAt(it) }
                    .filterIsInstance<WebView>()
                    .firstOrNull()
                held.view = null
                if (web != null) {
                    session.onRendererReleased(web) { session.releaseRenderer(web) }
                }
            },
        )
    }
}

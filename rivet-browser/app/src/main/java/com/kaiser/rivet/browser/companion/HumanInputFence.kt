package com.kaiser.rivet.browser.companion

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout

internal class HumanInputFence(context: Context, private val open: () -> Boolean) : FrameLayout(context) {
    fun refresh() {
        val enabled = open()
        if (!enabled) {
            findFocus()?.let {
                context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
                it.clearFocus()
            }
        }
        descendantFocusability = if (enabled) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = if (enabled) IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!open()) return event.keyCode != KeyEvent.KEYCODE_BACK
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent) = !open() || super.dispatchTouchEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent) =
        !open() || super.dispatchGenericMotionEvent(event)
}

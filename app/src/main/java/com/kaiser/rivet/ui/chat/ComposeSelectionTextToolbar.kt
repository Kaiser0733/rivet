package com.kaiser.rivet.ui.chat

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus

/**
 * Dialog text fields share the platform floating ActionMode with Compose's
 * [AndroidTextToolbar], but Compose's default menu item ids (0, 1, 2, ...) are not the
 * framework's [android.R.id.copy]/[android.R.id.paste]/... ids. On current Android releases
 * that floating menu can show Paste yet fail to execute it. Provide the dialog's own
 * ActionMode callback with the framework ids while keeping Compose's clipboard callbacks.
 */
private class DialogActionModeToolbar(
    private val view: View,
    private val fallback: TextToolbar,
) : TextToolbar {
    private var mode: ActionMode? = null
    private var anchor = Rect.Zero
    private var copy: (() -> Unit)? = null
    private var paste: (() -> Unit)? = null
    private var cut: (() -> Unit)? = null
    private var selectAll: (() -> Unit)? = null

    override val status: TextToolbarStatus
        get() = if (mode != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        anchor = rect
        copy = onCopyRequested
        paste = onPasteRequested
        cut = onCutRequested
        selectAll = onSelectAllRequested
        if (mode != null) {
            mode?.invalidate()
            mode?.invalidateContentRect()
            return
        }
        mode = if (view.isAttachedToWindow) {
            view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        } else null
    }

    override fun hide() {
        val active = mode
        mode = null
        active?.finish()
        clearActions()
    }

    private fun clearActions() {
        copy = null
        paste = null
        cut = null
        selectAll = null
    }

    private val callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = populate(menu)
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = populate(menu)
        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
            outRect.set(anchor.left.toInt(), anchor.top.toInt(), anchor.right.toInt(), anchor.bottom.toInt())
        }
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = when (item.itemId) {
                android.R.id.copy -> copy
                android.R.id.paste -> paste
                android.R.id.cut -> cut
                android.R.id.selectAll -> selectAll
                else -> return false
            }
            mode.finish()
            action?.invoke()
            return true
        }
        override fun onDestroyActionMode(mode: ActionMode) {
            this@DialogActionModeToolbar.mode = null
            clearActions()
        }
    }

    private fun populate(menu: Menu): Boolean {
        menu.clear()
        copy?.let { add(menu, android.R.id.copy, 0, android.R.string.copy) }
        paste?.let { add(menu, android.R.id.paste, 1, android.R.string.paste) }
        cut?.let { add(menu, android.R.id.cut, 2, android.R.string.cut) }
        selectAll?.let { add(menu, android.R.id.selectAll, 3, android.R.string.selectAll) }
        return true
    }

    private fun add(menu: Menu, id: Int, order: Int, titleRes: Int) {
        menu.add(0, id, order, titleRes).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    }
}

@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val view = LocalView.current
    val fallback = LocalTextToolbar.current
    val toolbar = remember(view, fallback) { DialogActionModeToolbar(view, fallback) }
    DisposableEffect(toolbar) { onDispose { toolbar.hide() } }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, content = content)
}

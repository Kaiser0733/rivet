package com.kaiser.rivet.ui.chat

import android.R as AndroidR
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private data class SelectionMenuSpec(
    val rect: Rect,
    val copy: Boolean,
    val paste: Boolean,
    val cut: Boolean,
    val selectAll: Boolean,
)

/**
 * Compose Dialog windows use a separate platform text ActionMode for long-press selection.
 * On current Android releases that ActionMode's menu items do not reliably complete Paste
 * (Compose's default toolbar still uses private menu item ids and the dialog's floating
 * window can lose the clipboard context). Dialog text fields use an in-composition selection
 * menu instead, keeping the dialog window focused while callbacks run.
 */
private class ComposeSelectionTextToolbar : TextToolbar {
    // CoreTextField calls showMenu from composition on every frame while selection is active.
    // Keep the callbacks off snapshot state and update the menu spec only when it changes, so
    // reopening the same menu does not invalidate composition in a loop.
    var menu by mutableStateOf<SelectionMenuSpec?>(null)
    var emptyShow by mutableStateOf(false)
    var debugShowSeen by mutableStateOf(false)
    var debugHideSeen by mutableStateOf(false)
    var debugHideCaller by mutableStateOf("")
    private var onCopy: (() -> Unit)? = null
    private var onPaste: (() -> Unit)? = null
    private var onCut: (() -> Unit)? = null
    private var onSelectAll: (() -> Unit)? = null

    override val status: TextToolbarStatus
        get() = if (menu != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        if (!debugShowSeen) debugShowSeen = true
        onCopy = onCopyRequested
        onPaste = onPasteRequested
        onCut = onCutRequested
        onSelectAll = onSelectAllRequested
        emptyShow = onCopyRequested == null && onPasteRequested == null &&
            onCutRequested == null && onSelectAllRequested == null
        menu = if (emptyShow) {
            null
        } else {
            SelectionMenuSpec(
                rect = rect,
                copy = onCopyRequested != null,
                paste = onPasteRequested != null,
                cut = onCutRequested != null,
                selectAll = onSelectAllRequested != null,
            )
        }
    }

    fun runCopy() = runAction(onCopy)
    fun runPaste() = runAction(onPaste)
    fun runCut() = runAction(onCut)
    fun runSelectAll() = runAction(onSelectAll)

    private fun runAction(action: (() -> Unit)?) {
        hide()
        action?.invoke()
    }

    override fun hide() {
        if (!debugHideSeen) {
            debugHideSeen = true
            debugHideCaller = Throwable().stackTrace.take(12).joinToString("|") { frame ->
                "${frame.className.substringAfterLast('.')}.${frame.methodName}"
            }
        }
        menu = null
        emptyShow = false
        onCopy = null
        onPaste = null
        onCut = null
        onSelectAll = null
    }
}

@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val toolbar = remember { ComposeSelectionTextToolbar() }
    // Modal dialogs own input while shown; some Android/Compose dialog windows do not propagate
    // a focused WindowInfo to their content, which makes CoreTextField hide its selection toolbar
    // and handles even though IME input works.
    val windowInfo = remember {
        object : WindowInfo {
            override val isWindowFocused: Boolean = true
        }
    }
    DisposableEffect(toolbar) { onDispose { toolbar.hide() } }
    CompositionLocalProvider(
        LocalTextToolbar provides toolbar,
        LocalWindowInfo provides windowInfo,
    ) {
        val menuTag = when {
            toolbar.menu != null -> "selection-menu-open"
            toolbar.emptyShow -> "selection-menu-empty"
            else -> "selection-menu-closed"
        } + ":show=${toolbar.debugShowSeen}:hide=${toolbar.debugHideSeen}:caller=${toolbar.debugHideCaller}"
        Box(Modifier.fillMaxSize().testTag(menuTag)) {
            content()
            toolbar.SelectionMenu()
        }
    }
}

@Composable
private fun ComposeSelectionTextToolbar.SelectionMenu() {
    val current = menu ?: return
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.roundToPx() }
    val margin = with(density) { 8.dp.roundToPx() }
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxWidth = constraints.maxWidth
        val maxHeight = constraints.maxHeight
        Box(Modifier.fillMaxSize().pointerInput(current.rect) {
            detectTapGestures { hide() }
        })
        Surface(
            modifier = Modifier
                .onSizeChanged { menuSize = it }
                .offset {
                    val width = menuSize.width
                    val height = menuSize.height
                    val maxX = (maxWidth - width - margin).coerceAtLeast(margin)
                    val x = current.rect.left.roundToInt().coerceIn(margin, maxX)
                    val below = current.rect.bottom.roundToInt() + gap
                    val above = current.rect.top.roundToInt() - gap - height
                    val maxY = (maxHeight - height - margin).coerceAtLeast(margin)
                    val y = (if (below + height <= maxHeight - margin) below else above)
                        .coerceIn(margin, maxY)
                    IntOffset(x, y)
                },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (current.copy) SelectionAction(stringResource(AndroidR.string.copy), ::runCopy)
                if (current.paste) SelectionAction(stringResource(AndroidR.string.paste), ::runPaste)
                if (current.cut) SelectionAction(stringResource(AndroidR.string.cut), ::runCut)
                if (current.selectAll) SelectionAction(stringResource(AndroidR.string.selectAll), ::runSelectAll)
            }
        }
    }
}

@Composable
private fun SelectionAction(label: String, action: () -> Unit) {
    TextButton(
        onClick = action,
        modifier = Modifier.height(48.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}


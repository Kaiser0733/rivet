package com.kaiser.rivet.ui.chat

import android.R as AndroidR
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

private data class SelectionMenuState(
    val rect: Rect,
    val copy: (() -> Unit)?,
    val paste: (() -> Unit)?,
    val cut: (() -> Unit)?,
    val selectAll: (() -> Unit)?,
)

/**
 * Compose Dialog windows use a separate platform text ActionMode for long-press selection.
 * On current Android releases that ActionMode's menu items do not reliably complete Paste
 * (Compose's default toolbar still uses private menu item ids and the dialog's floating
 * window can lose the clipboard context). Dialog text fields use an in-composition selection
 * menu instead, keeping the dialog window focused while callbacks run.
 */
private class ComposeSelectionTextToolbar : TextToolbar {
    var menu by mutableStateOf<SelectionMenuState?>(null)

    override val status: TextToolbarStatus
        get() = if (menu != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        menu = if (onCopyRequested == null && onPasteRequested == null &&
            onCutRequested == null && onSelectAllRequested == null) {
            null
        } else {
            SelectionMenuState(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested)
        }
    }

    override fun hide() {
        menu = null
    }
}

@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val toolbar = remember { ComposeSelectionTextToolbar() }
    DisposableEffect(toolbar) { onDispose { toolbar.hide() } }
    CompositionLocalProvider(LocalTextToolbar provides toolbar) {
        Box(Modifier.fillMaxSize()) {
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
    val position = remember(current.rect, gap, margin) {
        SelectionMenuPosition(current.rect, gap, margin)
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = { hide() },
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Surface(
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
                SelectionAction(stringResource(AndroidR.string.copy), current.copy)
                SelectionAction(stringResource(AndroidR.string.paste), current.paste)
                SelectionAction(stringResource(AndroidR.string.cut), current.cut)
                SelectionAction(stringResource(AndroidR.string.selectAll), current.selectAll)
            }
        }
    }
}

@Composable
private fun ComposeSelectionTextToolbar.SelectionAction(label: String, action: (() -> Unit)?) {
    if (action == null) return
    TextButton(
        onClick = {
            hide()
            action()
        },
        modifier = Modifier.height(48.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

private class SelectionMenuPosition(
    private val rect: Rect,
    private val gap: Int,
    private val margin: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val x = rect.left.roundToInt().coerceIn(margin, maxX)
        val below = rect.bottom.roundToInt() + gap
        val above = rect.top.roundToInt() - gap - popupContentSize.height
        val y = if (below + popupContentSize.height <= windowSize.height - margin) {
            below
        } else {
            above.coerceAtLeast(margin)
        }
        return IntOffset(x, y)
    }
}

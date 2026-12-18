package com.kaiser.rivet.ui.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

private data class TerminalSelectionMenu(
    val rect: Rect,
    val copy: (() -> Unit)?,
    val selectAll: (() -> Unit)?,
)

/**
 * Minimal selection toolbar for terminal output. Compose still owns the selection
 * handles; this draws only the actions the terminal needs (Copy, Select all) in the
 * existing terminal palette, so selection never depends on a platform ActionMode.
 */
@Composable
internal fun TerminalSelectionToolbar(content: @Composable () -> Unit) {
    var menu by remember { mutableStateOf<TerminalSelectionMenu?>(null) }
    val toolbar = remember {
        object : TextToolbar {
            override val status: TextToolbarStatus
                get() = if (menu == null) TextToolbarStatus.Hidden else TextToolbarStatus.Shown

            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) {
                menu = if (onCopyRequested == null && onSelectAllRequested == null) null
                else TerminalSelectionMenu(rect, onCopyRequested, onSelectAllRequested)
            }

            override fun hide() {
                menu = null
            }
        }
    }
    CompositionLocalProvider(LocalTextToolbar provides toolbar) {
        Box(Modifier.fillMaxSize()) {
            content()
            menu?.let { shown ->
                val provider = remember(shown.rect) { TerminalSelectionPosition(shown.rect) }
                Popup(
                    popupPositionProvider = provider,
                    properties = PopupProperties(focusable = false, dismissOnClickOutside = true, dismissOnBackPress = true),
                    onDismissRequest = { menu = null },
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = TerminalMenuSurface,
                        border = BorderStroke(1.dp, TerminalMenuLine),
                        shadowElevation = 6.dp,
                    ) {
                        Row {
                            shown.selectAll?.let { selectAll ->
                                TextButton(
                                    onClick = { selectAll() },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("Select all", color = TerminalMenuInk,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            shown.copy?.let { copy ->
                                TextButton(
                                    onClick = {
                                        copy()
                                        menu = null
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("Copy", color = TerminalMenuInk,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class TerminalSelectionPosition(private val rect: Rect) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val gap = 8
        val above = rect.top.toInt() - popupContentSize.height - gap
        val below = rect.bottom.toInt() + gap
        val y = if (below + popupContentSize.height <= windowSize.height) below else above
        val x = (rect.left + (rect.width - popupContentSize.width) / 2f).toInt()
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

private val TerminalMenuSurface = Color(0xFF17171A)
private val TerminalMenuLine = Color(0xFF2A2A2E)
private val TerminalMenuInk = Color(0xFFE8E8EA)

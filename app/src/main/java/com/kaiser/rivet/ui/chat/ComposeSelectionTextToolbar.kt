package com.kaiser.rivet.ui.chat

import android.R as AndroidR
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalWindowInfo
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
 * Compose's default AndroidTextToolbar uses private menu item ids (0, 1, 2, ...) instead of
 * Android's framework ids, so long-press Paste in a Compose Dialog window can show the menu
 * without performing the paste. Supply a dialog-local toolbar with stable clipboard callbacks
 * and render Copy/Paste/Cut/Select all inside the dialog window.
 */
private class InDialogTextToolbar : TextToolbar {
    var menu by mutableStateOf<SelectionMenuSpec?>(null)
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
        onCopy = onCopyRequested
        onPaste = onPasteRequested
        onCut = onCutRequested
        onSelectAll = onSelectAllRequested
        // CoreTextField calls showMenu from composition on every frame while selection is active.
        if (menu != null) return
        val spec = if (onCopyRequested == null && onPasteRequested == null &&
            onCutRequested == null && onSelectAllRequested == null) {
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
        if (spec != menu) menu = spec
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
        menu = null
        onCopy = null
        onPaste = null
        onCut = null
        onSelectAll = null
    }
}

@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val toolbar = remember { InDialogTextToolbar() }
    val windowInfo = remember {
        object : WindowInfo {
            override val isWindowFocused: Boolean = true
        }
    }
    // Keep the latest callbacks in stable holders so recomposition of the menu never
    // invalidates the text field or clears the active selection.
    val runCopy by rememberUpdatedState(toolbar::runCopy)
    val runPaste by rememberUpdatedState(toolbar::runPaste)
    val runCut by rememberUpdatedState(toolbar::runCut)
    val runSelectAll by rememberUpdatedState(toolbar::runSelectAll)
    DisposableEffect(toolbar) { onDispose { toolbar.hide() } }
    CompositionLocalProvider(
        LocalTextToolbar provides toolbar,
        LocalWindowInfo provides windowInfo,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            toolbar.SelectionMenu(runCopy, runPaste, runCut, runSelectAll)
        }
    }
}

@Composable
private fun InDialogTextToolbar.SelectionMenu(
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onCut: () -> Unit,
    onSelectAll: () -> Unit,
) {
    val current = menu
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.roundToPx() }
    val margin = with(density) { 8.dp.roundToPx() }
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxWidth = constraints.maxWidth
        val maxHeight = constraints.maxHeight
        if (current != null) {
            Box(Modifier.fillMaxSize().pointerInput(current.rect) {
                detectTapGestures { hide() }
            })
        }
        AnimatedVisibility(
            visible = current != null,
            enter = fadeIn(animationSpec = tween(120)),
            exit = fadeOut(animationSpec = tween(120)),
            modifier = if (current != null) Modifier else Modifier.fillMaxSize(),
        ) {
        val rect = current?.rect ?: return@AnimatedVisibility
        Surface(
            modifier = Modifier
                .onSizeChanged { menuSize = it }
                .offset {
                    val width = menuSize.width
                    val height = menuSize.height
                    val maxX = (maxWidth - width - margin).coerceAtLeast(margin)
                    val x = rect.left.roundToInt().coerceIn(margin, maxX)
                    val below = rect.bottom.roundToInt() + gap
                    val above = rect.top.roundToInt() - gap - height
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
                if (current.copy) SelectionAction(stringResource(AndroidR.string.copy), onCopy)
                if (current.paste) SelectionAction(stringResource(AndroidR.string.paste), onPaste)
                if (current.cut) SelectionAction(stringResource(AndroidR.string.cut), onCut)
                if (current.selectAll) SelectionAction(stringResource(AndroidR.string.selectAll), onSelectAll)
            }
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

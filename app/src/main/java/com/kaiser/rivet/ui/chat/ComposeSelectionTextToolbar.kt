package com.kaiser.rivet.ui.chat

import android.content.ClipDescription
import android.os.Handler
import android.os.Looper
import android.text.Html
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

internal const val DIALOG_SELECTION_MENU_TAG = "dialog-selection-menu"

internal data class SelectionMenuSpec(
    val rect: Rect,
    val canCopy: Boolean,
    val canPaste: Boolean,
    val canCut: Boolean,
    val canSelectAll: Boolean,
)

/**
 * Android's floating ActionMode owns a separate window whose clipboard read is denied when the
 * dialog does not hold window focus, so Paste appears but inserts nothing. This toolbar renders
 * inside the dialog's own composition, keeps focus in the dialog, and coalesces show/hide calls
 * from CoreTextField's composition on the next main-loop frame so recomposition cannot loop.
 */
internal class DialogSelectionToolbar(
    private val main: Handler = Handler(Looper.getMainLooper()),
) : TextToolbar {
    private var onCopy: (() -> Unit)? = null
    private var onPaste: (() -> Unit)? = null
    private var onCut: (() -> Unit)? = null
    private var onSelectAll: (() -> Unit)? = null
    private var target: SelectionMenuSpec? = null
    private var syncScheduled = false
    private var disposed = false

    var visible: SelectionMenuSpec? by mutableStateOf(null)
        private set

    override val status: TextToolbarStatus
        get() = if (visible != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        if (onCopyRequested == null && onPasteRequested == null &&
            onCutRequested == null && onSelectAllRequested == null
        ) {
            hide()
            return
        }
        onCopy = onCopyRequested
        onPaste = onPasteRequested
        onCut = onCutRequested
        onSelectAll = onSelectAllRequested
        target = SelectionMenuSpec(
            rect = rect,
            canCopy = onCopyRequested != null,
            canPaste = onPasteRequested != null,
            canCut = onCutRequested != null,
            canSelectAll = onSelectAllRequested != null,
        )
        scheduleSync()
    }

    override fun hide() {
        target = null
        scheduleSync()
    }

    fun runCopy() = runAction(onCopy, close = true)
    fun runPaste() = runAction(onPaste, close = true)
    fun runCut() = runAction(onCut, close = true)
    fun runSelectAll() = runAction(onSelectAll, close = false)

    private fun runAction(action: (() -> Unit)?, close: Boolean) {
        val call = action ?: return
        if (close) {
            target = null
            visible = null
            scheduleSync()
        }
        call()
    }

    private fun scheduleSync() {
        if (disposed || syncScheduled) return
        syncScheduled = true
        main.post {
            syncScheduled = false
            if (disposed) return@post
            val next = target
            if (visible != next) visible = next
            if (next == null) clearCallbacks()
        }
    }

    private fun clearCallbacks() {
        onCopy = null
        onPaste = null
        onCut = null
        onSelectAll = null
    }

    fun dispose() {
        disposed = true
        main.removeCallbacksAndMessages(null)
        visible = null
        target = null
        clearCallbacks()
    }
}

/** Reads items whose ClipData has no plain text field, such as HTML clipboard items. */
internal class CoercingClipboard(
    private val base: ClipboardManager,
    private val context: android.content.Context,
) : ClipboardManager by base {
    override fun getText(): AnnotatedString? {
        runCatching { base.getText() }.getOrNull()?.let { return it }
        val manager = context.getSystemService(android.content.ClipboardManager::class.java) ?: return null
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        val item = clip.getItemAt(0) ?: return null
        val text = sequenceOf<() -> String?>(
            { item.text?.toString() },
            { item.htmlText?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString() } },
            { item.coerceToText(context).toString() },
        ).mapNotNull { read -> runCatching { read() }.getOrNull() }
            .firstOrNull { it.isNotEmpty() } ?: return null
        return AnnotatedString(text)
    }

    override fun hasText(): Boolean {
        if (runCatching { base.hasText() }.getOrDefault(false)) return true
        val manager = context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
        val description = runCatching { manager.primaryClipDescription }.getOrNull() ?: return false
        return description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
            description.hasMimeType("text/uri-list")
    }
}

@Composable
internal fun ProvideRivetTextToolbar(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val baseClipboard = LocalClipboardManager.current
    val clipboard = remember(context, baseClipboard) { CoercingClipboard(baseClipboard, context) }
    val toolbar = remember { DialogSelectionToolbar() }
    // Modal dialogs own input while shown; their inner compose view can report no focus.
    val windowInfo = remember {
        object : WindowInfo {
            override val isWindowFocused: Boolean = true
        }
    }
    DisposableEffect(toolbar) { onDispose { toolbar.dispose() } }
    CompositionLocalProvider(
        LocalClipboardManager provides clipboard,
        LocalTextToolbar provides toolbar,
        LocalWindowInfo provides windowInfo,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            DialogSelectionOverlay(toolbar)
        }
    }
}

@Composable
private fun DialogSelectionOverlay(toolbar: DialogSelectionToolbar) {
    val spec = toolbar.visible ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var menuSize by remember { mutableStateOf(IntSize.Zero) }
        val gap = with(density) { 8.dp.roundToPx() }
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val x = if (menuSize.width > 0) {
            (spec.rect.center.x.roundToInt() - menuSize.width / 2)
                .coerceIn(0, (maxW - menuSize.width).coerceAtLeast(0))
        } else 0
        val above = spec.rect.top.roundToInt() - menuSize.height - gap
        val y = when {
            menuSize.height == 0 -> spec.rect.bottom.roundToInt() + gap
            above >= 0 -> above
            else -> (spec.rect.bottom.roundToInt() + gap)
                .coerceIn(0, (maxH - menuSize.height).coerceAtLeast(0))
        }
        Surface(
            modifier = Modifier
                .offset { IntOffset(x, y) }
                .onSizeChanged { menuSize = it }
                .zIndex(10f)
                .testTag(DIALOG_SELECTION_MENU_TAG),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 4.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (spec.canCut) MenuAction("Cut") { toolbar.runCut() }
                if (spec.canCopy) MenuAction("Copy") { toolbar.runCopy() }
                if (spec.canPaste) MenuAction("Paste") { toolbar.runPaste() }
                if (spec.canSelectAll) MenuAction("Select all") { toolbar.runSelectAll() }
            }
        }
    }
}

@Composable
private fun MenuAction(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

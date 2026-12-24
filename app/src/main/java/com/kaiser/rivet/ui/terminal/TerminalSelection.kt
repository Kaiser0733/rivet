package com.kaiser.rivet.ui.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.termux.terminal.TerminalBuffer

internal data class TerminalTextPosition(val row: Int, val column: Int) :
    Comparable<TerminalTextPosition> {
    override fun compareTo(other: TerminalTextPosition): Int =
        compareValuesBy(this, other, TerminalTextPosition::row, TerminalTextPosition::column)
}

internal data class TerminalTextSelection(
    val start: TerminalTextPosition,
    val end: TerminalTextPosition,
)


internal enum class TerminalSelectionHandle { Start, End }

internal data class TerminalRowSpan(val top: Float, val height: Float)

internal data class TerminalHandleAnchor(
    val handle: TerminalSelectionHandle,
    val position: TerminalTextPosition,
    val x: Float,
    val y: Float,
)

internal fun TerminalTextSelection.dragHandle(
    handle: TerminalSelectionHandle,
    pointer: TerminalTextPosition,
): TerminalTextSelection = when (handle) {
    TerminalSelectionHandle.Start -> copy(start = minOf(pointer, end))
    TerminalSelectionHandle.End -> copy(end = maxOf(pointer, start))
}

internal fun TerminalTextSelection.handleAnchors(
    cellWidthPx: Float,
    horizontalPaddingPx: Float,
    rows: Map<Int, TerminalRowSpan>,
): List<TerminalHandleAnchor> = buildList {
    rows[start.row]?.let { row ->
        add(TerminalHandleAnchor(
            handle = TerminalSelectionHandle.Start,
            position = start,
            x = horizontalPaddingPx + start.column * cellWidthPx,
            y = row.top + row.height,
        ))
    }
    rows[end.row]?.let { row ->
        add(TerminalHandleAnchor(
            handle = TerminalSelectionHandle.End,
            position = end,
            x = horizontalPaddingPx + (end.column + 1) * cellWidthPx,
            y = row.top + row.height,
        ))
    }
}

/**
 * Anchor the handle tips to the rendered selection edges. The terminal cell grid can be
 * measured independently from the actual font fallback (for example a proportional OEM
 * fallback for the monospace family), so using column * cellWidth drifts away from the
 * highlighted glyphs. The TextLayoutResult gives the real x edge and glyph bottom.
 */
internal fun TerminalTextSelection.renderedHandleAnchors(
    horizontalPaddingPx: Float,
    rows: Map<Int, TerminalRowSpan>,
    layouts: Map<Int, TextLayoutResult>,
    columnStarts: Map<Int, IntArray>,
): List<TerminalHandleAnchor>? {
    fun anchor(handle: TerminalSelectionHandle, position: TerminalTextPosition, end: Boolean): TerminalHandleAnchor? {
        val span = rows[position.row] ?: return null
        val layout = layouts[position.row] ?: return null
        val starts = columnStarts[position.row] ?: return null
        if (position.column < 0 || position.column + 1 >= starts.size) return null
        val first = starts[position.column]
        val last = starts[position.column + 1]
        val length = layout.layoutInput.text.length
        if (first < 0 || last <= first || last > length) return null
        val box = layout.getBoundingBox(if (end) last - 1 else first)
        val x = horizontalPaddingPx + if (end) box.right else box.left
        val y = span.top + box.bottom
        return TerminalHandleAnchor(handle, position, x, y)
    }
    val start = anchor(TerminalSelectionHandle.Start, start, end = false) ?: return null
    val end = anchor(TerminalSelectionHandle.End, end, end = true) ?: return null
    return listOf(start, end)
}

internal fun TerminalTextSelection.columnsOn(row: Int, columns: Int): IntRange? {
    if (row < start.row || row > end.row || columns <= 0) return null
    val first = (if (row == start.row) start.column else 0).coerceIn(0, columns - 1)
    val last = (if (row == end.row) end.column else columns - 1).coerceIn(0, columns - 1)
    return if (first <= last) first..last else null
}

internal fun terminalSelectionDrag(
    anchorRow: Int,
    wordRange: IntRange,
    pointer: TerminalTextPosition,
): TerminalTextSelection {
    val wordStart = TerminalTextPosition(anchorRow, wordRange.first)
    val wordEnd = TerminalTextPosition(anchorRow, wordRange.last)
    return when {
        pointer.row == anchorRow && pointer.column in wordRange ->
            TerminalTextSelection(wordStart, wordEnd)
        pointer >= wordEnd -> TerminalTextSelection(wordStart, pointer)
        else -> TerminalTextSelection(pointer, wordEnd)
    }
}

internal fun TerminalBuffer.wordColumnRange(
    externalRow: Int,
    column: Int,
    columns: Int,
): IntRange {
    val clamped = column.coerceIn(0, columns - 1)
    val row = getLine(externalRow)
    if (!isWordCell(row.getCellText(clamped))) return clamped..clamped
    var first = clamped
    while (first > 0 && isWordCell(row.getCellText(first - 1))) first--
    var last = clamped
    while (last + 1 < columns && isWordCell(row.getCellText(last + 1))) last++
    return first..last
}

private fun isWordCell(text: String): Boolean =
    text.isEmpty() || text.any { !it.isWhitespace() }

internal fun TerminalBuffer.selectAllSelection(columns: Int): TerminalTextSelection? {
    if (columns <= 0 || activeRows <= 0) return null
    val transcript = activeTranscriptRows
    val firstRow = -transcript
    val lastRow = activeRows - transcript - 1
    var top: TerminalTextPosition? = null
    var bottom: TerminalTextPosition? = null
    for (index in 0 until activeRows) {
        val row = getLine((index - transcript).coerceIn(firstRow, lastRow))
        var lastColumn = -1
        for (column in 0 until columns) {
            if (row.getCellText(column).any { !it.isWhitespace() }) lastColumn = column
        }
        if (lastColumn >= 0) {
            if (top == null) top = TerminalTextPosition(index, 0)
            bottom = TerminalTextPosition(index, lastColumn)
        }
    }
    val start = top ?: return null
    val end = bottom ?: return null
    return TerminalTextSelection(start, end)
}

internal fun TerminalBuffer.selectedText(
    selection: TerminalTextSelection,
    columns: Int,
): String {
    if (columns <= 0 || activeRows <= 0) return ""
    val transcript = activeTranscriptRows
    val firstRow = -transcript
    val lastRow = activeRows - transcript - 1
    if (lastRow < firstRow) return ""
    val top = selection.start.row.coerceIn(0, activeRows - 1)
    val bottom = selection.end.row.coerceIn(top, activeRows - 1)
    val text = StringBuilder()
    for (index in top..bottom) {
        if (index > top) text.append('\n')
        val row = getLine((index - transcript).coerceIn(firstRow, lastRow))
        val firstColumn = if (index == top) {
            selection.start.column.coerceIn(0, columns - 1)
        } else {
            0
        }
        val lastColumn = if (index == bottom) {
            selection.end.column.coerceIn(0, columns - 1)
        } else {
            columns - 1
        }
        val line = StringBuilder()
        for (column in firstColumn..lastColumn) line.append(row.getCellText(column))
        while (line.isNotEmpty() && line.last() == ' ') line.setLength(line.length - 1)
        text.append(line)
    }
    return text.toString()
}

@Composable
internal fun TerminalSelectionBar(
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = TerminalMenuSurface,
        border = BorderStroke(1.dp, TerminalMenuLine),
        shadowElevation = 6.dp,
    ) {
        Row {
            TextButton(
                onClick = onSelectAll,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    "Select all",
                    color = TerminalMenuInk,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            TextButton(
                onClick = onCopy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    "Copy",
                    color = TerminalMenuInk,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

internal val TerminalSelectionColor = Color(0xFF33415C)

private val TerminalMenuSurface = Color(0xFF17171A)
private val TerminalMenuLine = Color(0xFF2A2A2E)
private val TerminalMenuInk = Color(0xFFE8E8EA)

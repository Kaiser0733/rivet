package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.chat.ChatUiState
import com.kaiser.rivet.chat.decodeEntities

@Composable
internal fun rememberAnswerPages(state: ChatUiState, width: Int): StreamPages? {
    val raw = state.streamingText
    if (raw.length <= 128) return remember(raw) {
        if (raw.isBlank()) null else {
            val text = streamingAssistantText(decodeEntities(displaySafeText(raw)))
            StreamPages(emptyList(), 0, StreamPage(0, text))
        }
    }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)
    // A snapshot supplied without a producer ID isn't guaranteed to be an append.
    val standalone = raw.takeIf { state.streamingTextId == 0L }
    val answer = remember(state.streamingTextId, standalone, width, style, measurer) {
        StreamingAnswer { sample ->
            if (width <= 0) fallbackPageBreak(sample) else {
                val layout = measurer.measure(sample, style, constraints = Constraints(maxWidth = width))
                val line = layout.lineCount - 1
                val cut = layout.getLineStart(line)
                if (cut == 0) fallbackPageBreak(sample)
                else PageBreak(cut, if (sample[cut - 1] == '\n') line else Int.MAX_VALUE)
            }
        }
    }
    return answer.advance(raw).takeIf { answer.hasText }
}

// The LazyColumn's 6dp spacing belongs between messages, not between pages of one answer.
internal class TranscriptRows(private val list: LazyListScope) {
    private var hasPrevious = false

    fun item(key: Any? = null, content: @Composable () -> Unit) {
        val gap = hasPrevious
        hasPrevious = true
        list.item(key = key) { RowContent(gap, content) }
    }

    fun items(
        count: Int,
        key: ((Int) -> Any)? = null,
        oneMessage: Boolean = false,
        content: @Composable (Int) -> Unit,
    ) {
        if (count == 0) return
        val previous = hasPrevious
        hasPrevious = true
        list.items(count, key = key) { i ->
            RowContent(if (i == 0) previous else !oneMessage) { content(i) }
        }
    }

    fun <T> items(rows: List<T>, content: @Composable (T) -> Unit) =
        items(rows.size) { content(rows[it]) }

    @Composable
    private fun RowContent(gap: Boolean, content: @Composable () -> Unit) {
        if (gap) Box(Modifier.padding(top = 6.dp)) { content() } else content()
    }
}

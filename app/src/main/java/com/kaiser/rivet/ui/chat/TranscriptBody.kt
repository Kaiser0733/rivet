package com.kaiser.rivet.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.kaiser.rivet.agent.AgentConversationItem

internal data class TimelineDisplayEntry(
    val item: AgentConversationItem,
    val messageIndex: Int,
    val eventId: Long,
    val standaloneThinking: String?,
    /** Real message event that owns this think/tool row for paging; null keeps it always visible. */
    val pagingOwner: Long? = null,
)

internal val TurnPart<TimelineDisplayEntry>.firstEventId: Long
    get() = when (this) {
        is TurnPart.Process -> items.first().eventId
        is TurnPart.Answer -> item.eventId
        is TurnPart.Notice -> item.eventId
    }

internal val SegmentedTurn<TimelineDisplayEntry>.eventId: Long
    get() = userItem?.eventId ?: parts.first().firstEventId

internal sealed class TranscriptBodyRow(val key: String) {
    class Header(val turn: SegmentedTurn<TimelineDisplayEntry>, val open: Boolean) :
        TranscriptBodyRow("header/${turn.eventId}")

    class Part(val turn: SegmentedTurn<TimelineDisplayEntry>, val index: Int, part: TurnPart<TimelineDisplayEntry>) :
        TranscriptBodyRow(when (part) {
            is TurnPart.Process -> "process/${part.firstEventId}"
            is TurnPart.Answer -> "answer/${part.firstEventId}"
            is TurnPart.Notice -> "notice/${part.firstEventId}"
        })

    class File(turn: Long, val file: TurnDeliverable) : TranscriptBodyRow("file/$turn/${file.path}")
}

internal fun transcriptBodyRows(
    turns: List<SegmentedTurn<TimelineDisplayEntry>>,
    expanded: Set<Long>,
    files: Map<Int?, List<TurnDeliverable>>,
): List<TranscriptBodyRow> = buildList {
    for (turn in turns) {
        val open = !turn.spec.canFold || turn.eventId in expanded
        add(TranscriptBodyRow.Header(turn, open))
        // Folding hides tool/process rows only. Every answer and notice stays visible in order,
        // even when a model writes text alongside a tool call before the last process part.
        turn.parts.forEachIndexed { i, part ->
            if (!open && part is TurnPart.Process) return@forEachIndexed
            add(TranscriptBodyRow.Part(turn, i, part))
        }
        for (file in files[turn.userItem?.messageIndex].orEmpty()) add(TranscriptBodyRow.File(turn.eventId, file))
    }
}

private class AppliedPrefix(var start: Long)

@Composable
internal fun KeepReadingLine(
    list: LazyListState,
    start: Long,
    rows: List<TranscriptBodyRow>,
    beforeBody: Int,
    following: Boolean,
) {
    val applied = remember(list) { AppliedPrefix(start) }
    if (start == applied.start) return
    if (start < applied.start && !following) {
        // A whole turn can exceed Compose's nearby key map. Anchor an actual row, not the pager.
        val layout = list.layoutInfo
        for (item in layout.visibleItemsInfo) {
            if (item.index < list.firstVisibleItemIndex || item.size == 0) continue
            val index = rows.indexOfFirst { it.key == item.key }
            if (index < 0) continue
            val target = beforeBody + index
            SideEffect { list.requestScrollToItem(target, -item.offset) }
            break
        }
    }
    SideEffect { applied.start = start }
}

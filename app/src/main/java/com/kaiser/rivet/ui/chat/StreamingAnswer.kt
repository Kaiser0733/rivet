package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.chat.decodeEntities

internal const val STREAM_PAGE_CHARS = 2048

internal class StreamPage(val start: Int, val text: String, val maxLines: Int = Int.MAX_VALUE)

internal class StreamPages(
    private val sealed: List<StreamPage>,
    private val sealedCount: Int,
    private val tail: StreamPage,
) {
    val size = sealedCount + 1
    operator fun get(index: Int): StreamPage = if (index == sealedCount) tail else sealed[index]
}

internal data class PageBreak(val offset: Int, val lines: Int = Int.MAX_VALUE)

// One instance per append-only provider attempt. Retries can replace the text even if
// Compose never observed the empty preview between the two publications.
internal class StreamingAnswer(private val pageBreak: (String) -> PageBreak = ::fallbackPageBreak) {
    private var previous: CharSequence = ""
    private var cursor = PageCursor(pageBreak)
    val hasText: Boolean get() = cursor.hasText

    fun advance(raw: CharSequence): StreamPages {
        if (raw === previous) return cursor.pages
        if (raw.length <= previous.length) {
            previous = ""
            cursor = PageCursor(pageBreak)
        }
        val from = previous.length
        previous = raw
        return cursor.advance(raw, from)
    }
}

private class PageCursor(private val pageBreak: (String) -> PageBreak) {
    private val text = StringBuilder()
    private val images = StreamingImages(text)
    private var entityStart = -1
    private var beforeEntity: StreamingImages.Checkpoint? = null
    private var sealed = ArrayList<StreamPage>()
    private var sealedEnd = 0
    var pages = StreamPages(sealed, 0, StreamPage(0, ""))
        private set
    var hasText = false
        private set

    fun advance(raw: CharSequence, from: Int): StreamPages {
        images.changedFrom = text.length
        for (at in from until raw.length) {
            val c = raw[at]
            if (!hasText && !c.isWhitespace()) hasText = true
            when {
                c == '&' -> {
                    entityStart = at
                    beforeEntity = images.checkpoint()
                }
                entityStart >= 0 && c == ';' -> {
                    val entity = raw.substring(entityStart, at + 1)
                    val decoded = decodeEntities(entity)
                    entityStart = -1
                    if (decoded != entity) {
                        images.restore(beforeEntity!!)
                        beforeEntity = null
                        decoded.forEach(images::append)
                        continue
                    }
                    beforeEntity = null
                }
                entityStart >= 0 && c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c != '#' -> {
                    entityStart = -1
                    beforeEntity = null
                }
            }
            if (isBidiFormattingControl(c)) displaySafeText(c.toString()).forEach(images::append)
            else images.append(c)
        }
        val end = images.visibleEnd()
        val unchanged = minOf(end, images.changedFrom)
        if (unchanged < sealedEnd) {
            // Old snapshots may still be in a lazy item. Only append to their backing list;
            // fork before replacing any sealed page (e.g. a numeric entity finally closed).
            val firstChanged = sealed.binarySearchBy(unchanged) { it.start }
                .let { if (it >= 0) it else -it - 2 }
            sealedEnd = sealed[firstChanged].start
            sealed = ArrayList(sealed.subList(0, firstChanged))
        }
        while (end - sealedEnd > STREAM_PAGE_CHARS) {
            var limit = sealedEnd + STREAM_PAGE_CHARS
            if (text[limit - 1].isHighSurrogate() && text[limit].isLowSurrogate()) limit--
            val sample = text.substring(sealedEnd, limit)
            val cut = pageBreak(sample)
            sealed.add(StreamPage(sealedEnd, sample.substring(0, cut.offset), cut.lines))
            sealedEnd += cut.offset
        }
        pages = StreamPages(sealed, sealed.size, StreamPage(sealedEnd, text.substring(sealedEnd, end)))
        return pages
    }
}

internal fun fallbackPageBreak(sample: String): PageBreak {
    val newline = sample.lastIndexOf('\n')
    if (newline >= sample.length / 2) return PageBreak(newline + 1)
    val word = sample.indexOfLast { it.isWhitespace() }
    return PageBreak(if (word >= sample.length / 2) word + 1 else sample.length)
}

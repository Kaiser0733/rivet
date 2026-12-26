package com.kaiser.rivet.browser

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

data class ReaderChunk(
    val index: Int,
    val total: Int,
    val anchor: String,
    val text: String,
)

data class ReaderHit(val snippet: String, val offset: Int)
data class ReaderFindResult(val hits: List<ReaderHit>, val total: Int) {
    val limited: Boolean get() = hits.size < total
}

data class ReaderDocument(
    val url: String,
    val title: String,
    val text: String,
    val chunks: List<ReaderChunk>,
    val needsRenderer: Boolean,
)

/** Readability-style extraction with a small, deterministic scoring rule. */
object ReaderExtractor {
    const val CHUNK_CHARS = 12_000
    private const val MIN_TEXT = 240
    private val OPACITY_ZERO_REGEX = Regex("""(?:^|;)opacity:0(?:\.0+)?(?:;|$)""")
    private val SPACE_RUN = Regex("\\s+")
    private val HORIZONTAL_SPACE_RUN = Regex("[ \\t]+")
    private val BLANK_LINES = Regex("\\n{3,}")
    private val LINE_HEADING = Regex("^#{1,6}\\s+(.+)$")
    private val PREFIX_HEADING = Regex("(?m)^(#{1,6})\\s+(.+)$")
    private val BLOCK_TAGS = setOf("p", "div", "section", "article", "main", "ul", "ol",
        "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6", "br", "li")
    private val TABLE_BLOCKS = setOf("table", "tr", "td", "th", "caption", "figcaption")

    fun extract(html: String, url: String, visibleOnly: Boolean = true): ReaderDocument =
        extract(Jsoup.parse(html, url), html, url, visibleOnly)

    internal fun extract(doc: org.jsoup.nodes.Document, html: String, url: String, visibleOnly: Boolean): ReaderDocument {
        doc.select("[aria-hidden=true]").remove()
        if (visibleOnly) removeHidden(doc)
        val firstHeading = doc.selectFirst("h1")
        doc.select("script,style,noscript,template,svg,nav,header,footer,aside,form,iframe").remove()
        val title = doc.title().trim().ifEmpty {
            firstHeading?.text()?.trim().orEmpty()
        }
        val candidates = doc.select("article,main,[role=main],#content,.content,.post,.article,body")
        val winner = candidates.maxByOrNull(::score)
        val body = winner?.let(::renderMarkdown)?.trim().orEmpty().ifBlank {
            doc.body()?.text()?.trim().orEmpty()
        }
        val text = if (firstHeading != null && winner?.select("h1")?.contains(firstHeading) != true) {
            listOf(renderMarkdown(firstHeading), body).filter { it.isNotBlank() }.joinToString("\n\n")
        } else body
        val needsRenderer = needsRenderer(html, text, doc)
        val chunks = chunk(text, title)
        return ReaderDocument(url, title.ifBlank { url }, text, chunks, needsRenderer)
    }

    fun findDetailed(text: String, query: String, limit: Int = 10): ReaderFindResult {
        if (query.isBlank()) return ReaderFindResult(emptyList(), 0)
        val needle = query.lowercase()
        val lower = text.lowercase()
        val hits = mutableListOf<ReaderHit>()
        var total = 0
        var from = 0
        while (true) {
            val at = lower.indexOf(needle, from)
            if (at < 0) break
            total++
            if (hits.size < limit) {
                val start = (at - 80).coerceAtLeast(0)
                val end = (at + query.length + 120).coerceAtMost(text.length)
                hits += ReaderHit(text.substring(start, end).replace(SPACE_RUN, " ").trim(), at)
            }
            from = at + needle.length.coerceAtLeast(1)
        }
        return ReaderFindResult(hits, total)
    }

    fun find(text: String, query: String, limit: Int = 10): List<ReaderHit> =
        findDetailed(text, query, limit).hits

    fun chunkIndexForOffset(textLength: Int, offset: Int): Int =
        offset.coerceIn(0, (textLength - 1).coerceAtLeast(0)) / CHUNK_CHARS

    fun chunk(text: String, title: String = "", size: Int = CHUNK_CHARS, source: Boolean = false): List<ReaderChunk> {
        if (!source && text.isBlank()) return emptyList()
        if (hasPrefixHeading(text)) return chunkSlow(text, title, size)
        val total = ((text.length + size - 1) / size).coerceAtLeast(1)
        val chunks = ArrayList<ReaderChunk>(total)
        var lineStart = 0
        var lineEnd = text.indexOf('\n').let { if (it < 0) text.length else it }
        var anchor = title
        for (index in 0 until total) {
            val start = index * size
            val end = (start + size).coerceAtMost(text.length)
            while (lineEnd <= start && lineStart <= text.length) {
                headingAnchor(text.substring(lineStart, lineEnd))?.let {
                    anchor = it.ifBlank { title }
                }
                lineStart = lineEnd + 1
                lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            }
            val current = if (start > lineStart) {
                headingAnchor(text.substring(lineStart, start))?.ifBlank { title } ?: anchor
            } else anchor
            chunks += ReaderChunk(index, total, current, text.substring(start, end))
        }
        return chunks
    }

    private fun headingAnchor(line: String): String? {
        val clean = line.removeSuffix("\r")
        return LINE_HEADING.matchEntire(clean)?.groupValues?.get(1)?.trim()
    }

    // A line of only hashes can make the prefix regex span the following line. Keep that
    // old behaviour for those rare pages instead of teaching the fast path the quirk.
    private fun hasPrefixHeading(text: String): Boolean {
        var start = 0
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            var at = start
            var hashes = 0
            while (at < end && text[at] == '#' && hashes < 7) {
                hashes++
                at++
            }
            if (hashes in 1..6) {
                var rest = at
                while (rest < end && text[rest].isWhitespace()) rest++
                if (rest == end) return true
            }
            if (end == text.length) break
            start = end + 1
        }
        return false
    }

    private fun chunkSlow(text: String, title: String, size: Int): List<ReaderChunk> {
        val total = ((text.length + size - 1) / size).coerceAtLeast(1)
        return (0 until total).map { index ->
            val start = index * size
            val end = (start + size).coerceAtMost(text.length)
            val before = text.take(start)
            val anchor = PREFIX_HEADING.findAll(before).lastOrNull()
                ?.groupValues?.get(2)?.trim().orEmpty().ifBlank { title }
            ReaderChunk(index, total, anchor, text.substring(start, end))
        }
    }

    private fun removeHidden(doc: org.jsoup.nodes.Document) {
        doc.select("[hidden],input[type=hidden],[data-rivet-hidden=1]").remove()
        doc.select("[style]").forEach { element ->
            val style = element.attr("style").lowercase().replace(SPACE_RUN, "")
            if (style.contains("display:none") || style.contains("visibility:hidden") ||
                style.contains("visibility:collapse") ||
                OPACITY_ZERO_REGEX.containsMatchIn(style) || style.contains("left:-") ||
                style.contains("top:-9") || style.contains("transform:translate(-")) {
                element.remove()
            }
        }
    }

    private fun isSafeReaderHref(href: String): Boolean {
        val trimmed = href.trim()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    private fun score(element: Element): Int {
        val text = element.text().length
        val link = element.select("a").sumOf { it.text().length }
        val paragraphs = element.select("p").count()
        return text - link * 2 + paragraphs * 40
    }

    private fun renderMarkdown(element: Element): String {
        val out = StringBuilder()
        fun block(text: String, prefix: String = "", suffix: String = "\n\n") {
            val value = text.replace(HORIZONTAL_SPACE_RUN, " ").trim()
            if (value.isNotEmpty()) out.append(prefix).append(value).append(suffix)
        }
        fun inline(node: Node): String = when (node) {
            is TextNode -> node.text()
            is Element -> when (node.normalName()) {
                "br" -> " "
                "a" -> {
                    val label = node.text().trim()
                    val href = node.absUrl("href").ifBlank { node.attr("href") }
                    if (label.isNotEmpty() && isSafeReaderHref(href)) "[$label]($href)" else label
                }
                else -> {
                    val text = node.childNodes().joinToString("") { inline(it) }
                    if (node.normalName() in TABLE_BLOCKS) " $text " else text
                }
            }
            else -> ""
        }

        fun visit(node: Node) {
            when (node) {
                is TextNode -> out.append(node.text())
                is Element -> {
                    when (node.tagName().lowercase()) {
                        "h1" -> block(inline(node), "# ")
                        "h2" -> block(inline(node), "## ")
                        "h3" -> block(inline(node), "### ")
                        "h4" -> block(inline(node), "#### ")
                        "h5" -> block(inline(node), "##### ")
                        "h6" -> block(inline(node), "###### ")
                        "li" -> block(inline(node), "- ")
                        "pre" -> block(node.text(), "```\n", "\n```\n\n")
                        "p", "blockquote" -> block(inline(node))
                        "br" -> out.append('\n')
                        "a" -> out.append(inline(node))
                        else -> {
                            if (node.normalName() in TABLE_BLOCKS) {
                                out.append("\n\n")
                                for (child in node.childNodes()) visit(child)
                                out.append("\n\n")
                            } else if (node.normalName() in BLOCK_TAGS) {
                                for (child in node.childNodes()) visit(child)
                                out.append('\n')
                            } else for (child in node.childNodes()) visit(child)
                        }
                    }
                }
            }
        }
        visit(element)
        return out.toString().replace(BLANK_LINES, "\n\n").trim()
    }

    private fun needsRenderer(html: String, text: String, doc: org.jsoup.nodes.Document): Boolean {
        if (text.length < MIN_TEXT) return true
        if (html.length > 4_000 && text.length < html.length / 25) return true
        val roots = doc.select("#root,#app,[data-reactroot],[ng-app]")
        return roots.any { it.children().isEmpty() } && doc.select("script").isNotEmpty()
    }
}

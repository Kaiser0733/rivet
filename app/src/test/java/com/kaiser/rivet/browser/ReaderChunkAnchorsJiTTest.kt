package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChunkAnchorsJiTTest {
    private val heading = Regex("(?m)^(#{1,6})\\s+(.+)$")

    private fun reference(text: String, title: String, size: Int, source: Boolean): List<ReaderChunk> {
        if (!source && text.isBlank()) return emptyList()
        val total = ((text.length + size - 1) / size).coerceAtLeast(1)
        return (0 until total).map { index ->
            val start = index * size
            val end = (start + size).coerceAtMost(text.length)
            val before = text.take(start)
            val anchor = heading.findAll(before).lastOrNull()?.groupValues?.get(2)?.trim()
                .orEmpty().ifBlank { title }
            ReaderChunk(index, total, anchor, text.substring(start, end))
        }
    }

    @Test fun chunkAnchorsAndTextMatchThePrefixScanForEveryBoundary() {
        val text = buildString {
            append("# Title\n")
            append("first paragraph\n")
            append("## Section two\n")
            append("text ".repeat(400)).append('\n')
            append("### Partial heading that crosses a boundary ")
            append("more heading text ".repeat(30)).append('\n')
            append("tail\n")
            append("#\n")
            append("## \n")
            append("end without newline")
        }
        for (size in listOf(1, 2, 7, 23, 97, 511, 12_000)) {
            assertEquals(reference(text, "page title", size, false),
                ReaderExtractor.chunk(text, "page title", size, false))
            assertEquals(reference(text, "page title", size, true),
                ReaderExtractor.chunk(text, "page title", size, true))
        }
        assertEquals(emptyList<ReaderChunk>(), ReaderExtractor.chunk(" \n\n ", "title"))
        assertEquals(reference("", "title", 10, true), ReaderExtractor.chunk("", "title", 10, true))
        val crlf = "# Head\r\nbody line\r\nsecond " + "x".repeat(50) + "\r\n## Next\r\ntext"
        for (size in listOf(5, 19, 64)) {
            assertEquals(reference(crlf, "title", size, true),
                ReaderExtractor.chunk(crlf, "title", size, true))
        }
        val normal = buildString {
            append("# Title\n")
            append("first paragraph\n")
            append("## Section two\n")
            append("text ".repeat(400)).append('\n')
            append("### A heading with words ".repeat(30)).append('\n')
            append("tail\nend without newline")
        }
        for (size in listOf(1, 7, 23, 97, 511, 12_000)) {
            assertEquals(reference(normal, "page title", size, false),
                ReaderExtractor.chunk(normal, "page title", size, false))
        }
    }

    @Test fun chunkingCostDoesNotGrowWithTheScannedPrefix() {
        fun text(paragraphs: Int) = buildString {
            repeat(paragraphs) { index -> append("Paragraph $index ").append("w".repeat(100)).append("\n\n") }
        }
        fun medianMs(paragraphs: Int): Double {
            val value = text(paragraphs)
            repeat(2) { ReaderExtractor.chunk(value) }
            val samples = LongArray(5)
            repeat(5) { index ->
                val started = System.nanoTime()
                ReaderExtractor.chunk(value)
                samples[index] = System.nanoTime() - started
            }
            return samples.sorted()[2] / 1_000_000.0
        }
        val small = medianMs(1_000)
        val large = medianMs(4_000)
        println("PERF|browser.chunk_scale_ms|small=$small|large=$large")
        assertTrue("Chunking scaled with the prefix it rescanned: $small -> $large", large <= small * 8.0)
    }
}

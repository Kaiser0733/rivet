package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderRegexCompilationJiTTest {
    private fun html() = buildString {
        append("<html><body><article>")
        repeat(2_000) { index ->
            append("<p>Paragraph $index ").append("word ".repeat(20)).append("</p>")
        }
        append("</article></body></html>")
    }

    @Test fun extractionDoesNotRecompileItsPatternsForEveryParagraph() {
        val page = html()
        val patterns = ReaderExtractor::class.java.declaredFields.mapNotNull { field ->
            field.isAccessible = true
            val value = field.get(ReaderExtractor)
            if (value is Regex) field.name to value else null
        }.toMap()
        val required = setOf("SPACE_RUN", "HORIZONTAL_SPACE_RUN", "BLANK_LINES", "PREFIX_HEADING")
        assertTrue("ReaderExtractor must keep compiled regex fields: found ${patterns.keys}",
            patterns.keys.containsAll(required))
        val first = ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true)
        val second = ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true)
        assertTrue(first.text.contains("Paragraph 0"))
        assertEquals(first.text, second.text)
        repeat(5) { ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true) }
        val samples = LongArray(5)
        repeat(5) { index ->
            val started = System.nanoTime()
            ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true)
            samples[index] = System.nanoTime() - started
        }
        val medianMs = samples.sorted()[2] / 1_000_000.0
        println("PERF|browser.extract_html_2000_paragraphs|median_ms=$medianMs")
        assertTrue("Reader extraction took $medianMs ms", medianMs < 250.0)
    }
}

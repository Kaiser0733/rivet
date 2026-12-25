package com.kaiser.rivet.browser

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
        repeat(2) { ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true) }
        val samples = LongArray(5)
        repeat(5) { index ->
            val started = System.nanoTime()
            ReaderExtractor.extract(page, "https://example.test/article", visibleOnly = true)
            samples[index] = System.nanoTime() - started
        }
        val medianMs = samples.sorted()[2] / 1_000_000.0
        println("PERF|browser.extract_html_2000_paragraphs|median_ms=$medianMs")
        assertTrue("Reader extraction spent $medianMs ms compiling patterns per block", medianMs < 20.0)
    }
}

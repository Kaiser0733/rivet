package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.chat.decodeEntities
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingAnswerTest {
    private fun StreamPages.join() = (0 until size).joinToString("") { this[it].text }
    private fun reference(raw: String) = streamingAssistantText(decodeEntities(displaySafeText(raw)))

    @Test fun everyPrefixAgreesWithTheOldTwoPassFilter() {
        val fragments = listOf("!", "![", "](", "<", ">", ")", "]", "[", "a", "\n", "\r", " ",
            "\t", "\u000B", "\u0085", "\u00a0", "\u2003", "\u2028", "\u202E", "😃",
            "&#33;", "&#91;", "&lt;", "&#x29;", "&#00093;", "&amp;", "&", ";", "\\",
            "![a](b)", "![x](<a)b", "![![", "](<>", "![x]", "![x](<", "!)", "([")
        val random = Random(731953)
        val cases = listOf(
            "!![ok](x)[open", "![outer](<abc)![inner](q)final>) text",
            "![outer](<ab)![inner](<q)![last](z)>)) after", "![x](<y)![z](ab) rest>)",
            "![x](<>) ![o](<a\nb>)", "A&#33;&#91;b](q)B", "\u202E&#x202E;&#x1F604;",
            "one![x](a![b](c))!", "![x](<a![])!<fail![y](d)", "![x](<>x)",
        ) + List(450) { List(random.nextInt(6, 42)) { fragments.random(random) }.joinToString("") }
        for (source in cases) {
            val answer = StreamingAnswer()
            for (end in 0..source.length) {
                val prefix = source.take(end)
                assertEquals("prefix $end of $source", reference(prefix), answer.advance(prefix).join())
            }
        }
    }

    @Test fun giantParagraphKeepsEveryCharacterAndDoesNotRelayoutItsPrefix() {
        val probes = mutableListOf<Int>()
        val answer = StreamingAnswer { sample ->
            probes += sample.length
            fallbackPageBreak(sample)
        }
        val first = "HEAD " + "a".repeat(98_160) + "😃 🇮🇳 e\u0301 " + "word ".repeat(60) + "tail"
        val start = answer.advance(first)
        val calls = probes.size
        val delta = " more![](x)"
        val counted = CountingText(first + delta)
        val grown = answer.advance(counted)
        assertEquals("a delta must not inspect the old raw prefix", delta.length, counted.reads)
        assertEquals(first + " more", grown.join())
        assertEquals(first, start.join())
        assertTrue(grown.size > 40)
        assertEquals("a small delta must not measure earlier pages", calls, probes.size)
        for (i in 0 until start.size - 1) assertSame(start[i], grown[i])
        for (i in 0 until grown.size) assertTrue(grown[i].text.length <= 2048)
        assertTrue(probes.all { it <= 2048 })
    }

    private class CountingText(private val value: String) : CharSequence {
        var reads = 0
        override val length: Int get() = value.length
        override fun get(index: Int): Char {
            reads++
            return value[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
            reads += endIndex - startIndex
            return value.substring(startIndex, endIndex)
        }
    }

    @Test fun anInvalidatedImageOrEntityCanChangeAlreadySealedPagesWithoutChangingOldSnapshots() {
        val answer = StreamingAnswer()
        val head = "prefix ".repeat(580)
        val url = head + "![x](<abc)" + "second ".repeat(1000)
        val pending = answer.advance(url)
        val before = pending.join()
        assertEquals(reference(url), before)
        assertEquals(head + "!", answer.advance(url + ">)!!").join())
        assertEquals(before, pending.join())

        val number = "&#" + "0".repeat(6800) + "33"
        val entity = StreamingAnswer()
        val old = entity.advance(number)
        assertEquals("", entity.advance(number + ";").join())
        assertEquals("!x", entity.advance(number + ";x").join())
        assertEquals(number, old.join())
    }

    @Test fun veryLongHiddenImageAndLongWhitespacePrefixCanGrowAcrossPublications() {
        val answer = StreamingAnswer()
        val blank = " ".repeat(12_500)
        answer.advance(blank)
        assertTrue(!answer.hasText)
        val start = blank + "begin ![name](<"
        var raw = start
        repeat(64) {
            raw += "a ".repeat(100)
            assertEquals(blank + "begin ", answer.advance(raw).join())
        }
        assertTrue(answer.hasText)
        assertEquals(reference(raw + ">) ok"), answer.advance(raw + ">) ok").join())
    }

    @Test fun aShorterOrSameSizeReplacementCannotReuseStalePages() {
        val answer = StreamingAnswer()
        val previous = answer.advance("FIRST ".repeat(1200))
        assertEquals("retry", answer.advance("retry").join())
        assertEquals("again", answer.advance("again").join())
        assertEquals("FIRST ".repeat(1200), previous.join())
    }
}

package com.kaiser.rivet.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingAssistantTextTest {
    @Test fun plainTextAndPunctuationPreserveTheStreamingSuffixRule() {
        val examples = mapOf(
            "" to "",
            "No images here." to "No images here.",
            "Wait!" to "Wait",
            "Wait!!" to "Wait!",
            "one! two" to "one! two",
            "unmatched [x](url)" to "unmatched [x](url)",
        )
        for ((input, expected) in examples) assertEquals(input, expected, streamingAssistantText(input))
    }

    @Test fun completeAndUnfinishedImagesAreHiddenButMalformedOnesRemainText() {
        val image = "![two](<an image.png>)"
        for (end in 1..image.length)
            assertEquals("at $end", "See: ", streamingAssistantText("See: " + image.take(end)))
        val examples = mapOf(
            "A![one](a)![two](<b c>)B" to "AB",
            "A![one](not a URL)B" to "A![one](not a URL)B",
            "A![one\nB" to "A![one\nB",
            "!![ok](url)[joined" to "",
            "\\![](x)B" to "\\B",
        )
        for ((input, expected) in examples) assertEquals(input, expected, streamingAssistantText(input))
    }
}

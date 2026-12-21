package com.kaiser.rivet.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFieldResolverTest {
    @Test fun aRefIsTriedBeforeLabelAriaPlaceholderNameAndSelector() {
        val stages = BrowserFieldResolver.stages("#19")
        assertEquals(BrowserFieldResolver.Stage.Ref, stages.first())
        assertEquals(BrowserFieldResolver.Stage.Selector, stages.last())
        assertTrue(stages.indexOf(BrowserFieldResolver.Stage.Label) <
            stages.indexOf(BrowserFieldResolver.Stage.Aria))
        assertTrue(stages.indexOf(BrowserFieldResolver.Stage.Aria) <
            stages.indexOf(BrowserFieldResolver.Stage.Placeholder))
        assertTrue(stages.indexOf(BrowserFieldResolver.Stage.Placeholder) <
            stages.indexOf(BrowserFieldResolver.Stage.Name))
    }

    @Test fun aVisibleLabelDoesNotStartWithRefButStillEndsAtSelector() {
        val stages = BrowserFieldResolver.stages("Search Wikipedia")
        assertEquals(BrowserFieldResolver.Stage.Label, stages.first())
        assertEquals(BrowserFieldResolver.Stage.Selector, stages.last())

        val script = BrowserFieldResolver.script("Search Wikipedia", "Rivet", includeSelector = false)
        assertTrue(script.contains("aria-label"))
        assertTrue(script.contains("placeholder"))
        assertTrue(!script.contains("includeSelector"))
    }

    @Test fun theSensitiveFieldHintUsesTheSameLabelTextAsResolution() {
        val script = BrowserFieldResolver.script("Password", "secret", includeSelector = false)
        assertTrue(script.contains("var hint=fieldText(el)+' '+ac;"))
    }
}

package com.kaiser.rivet.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRendererUseTest {
    @Test fun aQuietReadEscalationStillCountsAsVisualActivity() {
        assertTrue(BrowserVisualPolicy.visualActive(
            agentRunActive = true,
            agentRendererUse = true,
            rendererAlive = true,
        ))
    }

    @Test fun aManualOpenWithNoRunIsNotVisualActivity() {
        assertFalse(BrowserVisualPolicy.visualActive(
            agentRunActive = false,
            agentRendererUse = false,
            rendererAlive = true,
        ))
    }

    @Test fun endingTheRunOrLosingTheRendererDropsVisualActivity() {
        assertFalse(BrowserVisualPolicy.visualActive(true, true, false))
        assertFalse(BrowserVisualPolicy.visualActive(false, true, true))
    }
}

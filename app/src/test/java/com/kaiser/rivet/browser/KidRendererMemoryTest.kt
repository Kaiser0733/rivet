package com.kaiser.rivet.browser

import org.junit.Assert.*
import org.junit.Test

class KidRendererMemoryTest {
    private val mib = 1024L * 1024L

    @Test fun reservedHeadroomIsNotReportedAsAllAvailableSystemRam() {
        val budget = BrowserGovernor.decide(BrowserMemorySignals(490 * mib))
        val reason = BrowserGovernor.refusalReason(budget)
        assertTrue(reason, reason.contains("40 MiB") && reason.contains("60 MiB"))
        assertTrue(reason, reason.contains("reserve", true) && reason.contains("close", true))
    }

    @Test fun aCrossedPressureLimitIsNotCalledLowSystemHeadroom() {
        val budget = BrowserGovernor.decide(BrowserMemorySignals(1024 * mib,
            observedBrowserBytes = 265 * mib), BrowserMemoryLimit.Mb250)
        val reason = BrowserGovernor.refusalReason(budget)
        assertTrue(reason, reason.contains("265") && reason.contains("250") && reason.contains("estimate", true))
    }

    @Test fun allocationFailureOnTheChatCardNamesMemoryAndANondestructiveRecovery() {
        val card = browserNoticeCopy("browser_renderer_oom", "The renderer ran out of memory.")
        assertTrue(card.text, card.text.contains("memory", true) && card.text.contains("close", true))
        assertTrue(card.retry)
    }

    @Test fun theExistingSafetyGateStillAppliesOnBothSidesOfTheBoundary() {
        for ((available, allowed) in listOf(509 to false, 510 to true)) {
            val budget = BrowserGovernor.decide(BrowserMemorySignals(available * mib))
            assertEquals(allowed, BrowserGovernor.canOpenRenderer(budget.tier, true))
        }
    }
}

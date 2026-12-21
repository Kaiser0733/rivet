package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.ReaderService
import java.io.File
import java.time.Instant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingCleanupJiTTest {
    @Test fun runtimeSnapshotDropsTheStaticUnknownBoilerplate() {
        val facts = RuntimeSnapshot.Facts("proj", listOf("grant"), AutonomyMode.Ask, subagents = false)
        val rendered = RuntimeSnapshot.render(facts, Instant.EPOCH)
        assertTrue(rendered, "account: unknown" in rendered && "quota: unknown" in rendered)
        assertFalse(rendered, "Run/version: unknown" in rendered)
        assertFalse(rendered, "GPU/start/ETA/cancellations" in rendered)
    }

    @Test fun deadAlarmReaderAndUnusedGuidanceHelpersAreGone() {
        assertTrue(runCatching { Class.forName("com.kaiser.rivet.browser.WakeBrowser") }.isFailure)
        assertFalse(ReaderService::class.java.declaredMethods.any { it.name == "fetchForWake" })
        assertFalse(ToolGuidance::class.java.declaredMethods.any { it.name == "render" })

        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val context = root.resolve("java/com/kaiser/rivet/agent/InternalContext.kt").readText()
        assertFalse(context, "deferLiveSnapshots" in context)
        assertFalse(context, "snapshotAnchor" in context)
    }
}

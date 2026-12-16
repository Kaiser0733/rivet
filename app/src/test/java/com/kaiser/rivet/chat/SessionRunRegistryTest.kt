package com.kaiser.rivet.chat

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class SessionRunRegistryTest {
    @Test fun sameSessionReentryCannotReplaceLiveClaim() {
        val registry = SessionRunRegistry(RuntimeEnvironment.getApplication())
        val first = SessionRun(ChatUiState(currentSessionId = "one"))
        val competing = SessionRun(ChatUiState(currentSessionId = "one"))
        val independent = SessionRun(ChatUiState(currentSessionId = "two"))
        registry.begin(first)
        registry.begin(competing)
        registry.begin(independent)

        assertSame(first, registry.activeRuns.value["one"])
        assertTrue(registry.isActive(independent))
        assertFalse(registry.isActive(competing))
        registry.finish(competing)
        assertSame(first, registry.activeRuns.value["one"])
        registry.finish(first)
        registry.begin(competing)
        registry.finish(first)
        assertSame(competing, registry.activeRuns.value["one"])
    }
}

package com.kaiser.rivet.browser

import com.kaiser.rivet.browser.BrowserBackend.BUILT_IN
import com.kaiser.rivet.browser.BrowserBackend.COMPANION
import com.kaiser.rivet.browser.BrowserBackend.DISABLED
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserBackendRouterTest {
    private val saved = mutableListOf<BrowserBackend>()
    private val calls = mutableListOf<String>()
    private var reply = BrowserLink.READY
    private var closed = true
    private var busy = false
    private var commits = true
    private val router = BrowserBackendRouter(BUILT_IN, { saved.add(it); commits },
        { calls += "status"; reply }, { calls += "fence"; closed })
    private suspend fun choose(backend: BrowserBackend) = router.choose(backend) { busy }

    @Test fun coldDefaultAndStaleToolsCannotSurviveAnEngineRoundTrip() = runBlocking {
        val ticket = router.current.value
        assertTrue(ticket.builtIn)
        assertTrue(calls.isEmpty())
        choose(COMPANION)
        assertEquals(listOf("status", "fence"), calls)
        assertEquals(listOf(COMPANION), saved)
        assertFalse(router.current.value.builtIn)
        assertThrows(BrowserFailure::class.java) { router.enter(ticket) }
        assertThrows(BrowserFailure::class.java) { router.enter() }
        choose(BUILT_IN)
        assertEquals(listOf(COMPANION, BUILT_IN), saved)
        assertThrows(BrowserFailure::class.java) { router.enter(ticket) }
        router.enter()
        router.leave()
    }

    @Test fun noWorkCanBeTransferredDuringQueuedTurnActiveActionOrTeardown() = runBlocking {
        busy = true
        choose(COMPANION)
        assertTrue(calls.isEmpty())
        busy = false
        router.enter()
        try { choose(COMPANION) } finally { router.leave() }
        assertFalse("fence" in calls)
        closed = false
        choose(COMPANION)
        assertTrue(router.current.value.builtIn)
        assertTrue(saved.isEmpty())
    }

    @Test fun probesAreExplicitAndRevocationNeverTriggersFallbackOrRelaunch() = runBlocking {
        for (state in BrowserLink.entries.filterNot { it.selectable }) {
            reply = state
            assertEquals(state.message, choose(COMPANION))
            assertTrue(router.current.value.builtIn)
        }
        reply = BrowserLink.PRIVATE
        choose(COMPANION)
        var launches = 0
        assertNull(router.open { launches++; true })
        assertEquals(1, launches)
        for (state in BrowserLink.entries.filterNot { it.selectable }) {
            reply = state
            assertEquals(state.message, router.open { launches++; true })
            assertEquals(COMPANION, router.current.value.backend)
        }
        assertEquals(1, launches)
        assertEquals(listOf(COMPANION), saved)
    }

    @Test fun installedNotRunningCompanionCanBeSelectedAndOpened() = runBlocking {
        reply = BrowserLink.NOT_RUNNING
        assertNotEquals(BrowserLink.NOT_RUNNING.message, choose(COMPANION))
        assertEquals(COMPANION, router.current.value.backend)
        var launches = 0
        assertNull(router.open { launches++; true })
        assertEquals(1, launches)
    }

    @Test fun cancellationWhileFencingAlwaysUnlocksWithoutSaving() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val router = BrowserBackendRouter(BUILT_IN, { saved.add(it) }, { BrowserLink.READY }, {
            started.complete(Unit)
            CompletableDeferred<Boolean>().await()
        })
        val job = async { router.choose(COMPANION) { false } }
        started.await()
        assertEquals(DISABLED, router.current.value.backend)
        assertThrows(BrowserFailure::class.java) { router.enter() }
        assertNotNull(router.open { error("no launch while switching") })
        job.cancelAndJoin()
        assertTrue(saved.isEmpty())
        assertTrue(router.current.value.builtIn)
        assertEquals(BrowserLink.READY.message, router.checkStatus())
    }

    @Test fun failedSaveDisablesBothUntilAConfirmedExplicitChoice() = runBlocking {
        commits = false
        choose(COMPANION)
        assertEquals(DISABLED, router.current.value.backend)
        assertNotNull(router.open { error("no launch on failed commit") })
        commits = true
        choose(BUILT_IN)
        assertTrue(router.current.value.builtIn)
    }

    @Test fun aTurnStartingDuringTheProbeCancelsTheSwitch() = runBlocking {
        val router = BrowserBackendRouter(BUILT_IN, { error("unexpected save") },
            { busy = true; BrowserLink.READY }, { error("unexpected fence") })
        router.choose(COMPANION) { busy }
        assertTrue(router.current.value.builtIn)
    }

    @Test fun stateCanBeCheckedWithoutChangingBrowserOrOpeningWindow() = runBlocking {
        reply = BrowserLink.VERIFY
        assertEquals(BrowserLink.VERIFY.message, router.checkStatus())
        assertTrue(router.current.value.builtIn)
        assertNotNull(router.open { error("no launch while built-in") })
        assertEquals(listOf("status"), calls)
        assertTrue(saved.isEmpty())
    }
}

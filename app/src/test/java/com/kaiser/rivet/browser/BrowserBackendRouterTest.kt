package com.kaiser.rivet.browser

import com.kaiser.rivet.browser.BrowserBackend.BUILT_IN
import com.kaiser.rivet.browser.BrowserBackend.DISABLED
import com.kaiser.rivet.browser.BrowserBackend.FIREFOX
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserBackendRouterTest {
    private val saved = mutableListOf<BrowserBackend>()
    private val calls = mutableListOf<String>()
    private var reply = BrowserLink.NOT_PAIRED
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
        choose(FIREFOX)
        assertEquals(listOf("status", "fence"), calls)
        assertEquals(listOf(FIREFOX), saved)
        assertFalse(router.current.value.builtIn)
        assertThrows(BrowserFailure::class.java) { router.enter(ticket) }
        assertThrows(BrowserFailure::class.java) { router.enter() }
        router.enterForSelectedBackend()
        router.leave()
        choose(BUILT_IN)
        assertEquals(listOf(FIREFOX, BUILT_IN), saved)
        assertThrows(BrowserFailure::class.java) { router.enter(ticket) }
        router.enter()
        router.leave()
    }

    @Test fun noWorkCanBeTransferredDuringQueuedTurnActiveActionOrTeardown() = runBlocking {
        busy = true
        choose(FIREFOX)
        assertTrue(calls.isEmpty())
        busy = false
        router.enter()
        try { choose(FIREFOX) } finally { router.leave() }
        assertFalse("fence" in calls)
        closed = false
        choose(FIREFOX)
        assertTrue(router.current.value.builtIn)
        assertTrue(saved.isEmpty())
    }

    @Test fun unpairedFirefoxCanBeSelectedToStartPairingButUnavailableRelayCannot() = runBlocking {
        reply = BrowserLink.RELAY_UNAVAILABLE
        assertFalse(reply.selectable)
        assertEquals(reply.message, choose(FIREFOX))
        assertTrue(router.current.value.builtIn)
        assertTrue(saved.isEmpty())
        for (state in listOf(BrowserLink.NOT_PAIRED, BrowserLink.PAIRING_REQUIRED,
                BrowserLink.DISCONNECTED, BrowserLink.READY)) {
            reply = state
            assertTrue(state.selectable)
            assertNotEquals(state.message, choose(FIREFOX))
            assertEquals(FIREFOX, router.current.value.backend)
            assertEquals("Built-in browser selected.", router.choose(BUILT_IN) { false })
            assertTrue(router.current.value.builtIn)
        }
    }

    @Test fun cancellationWhileFencingAlwaysUnlocksWithoutSaving() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val router = BrowserBackendRouter(BUILT_IN, { saved.add(it) }, { BrowserLink.NOT_PAIRED }, {
            started.complete(Unit)
            CompletableDeferred<Boolean>().await()
        })
        val job = async { router.choose(FIREFOX) { false } }
        started.await()
        assertEquals(DISABLED, router.current.value.backend)
        assertThrows(BrowserFailure::class.java) { router.enter() }
        job.cancelAndJoin()
        assertTrue(saved.isEmpty())
        assertTrue(router.current.value.builtIn)
        assertEquals(BrowserLink.NOT_PAIRED.message, router.checkStatus())
    }

    @Test fun failedSaveDisablesBothUntilAConfirmedExplicitChoice() = runBlocking {
        commits = false
        choose(FIREFOX)
        assertEquals(DISABLED, router.current.value.backend)
        commits = true
        choose(BUILT_IN)
        assertTrue(router.current.value.builtIn)
    }

    @Test fun aTurnStartingDuringTheProbeCancelsTheSwitch() = runBlocking {
        val router = BrowserBackendRouter(BUILT_IN, { error("unexpected save") },
            { busy = true; BrowserLink.NOT_PAIRED }, { error("unexpected fence") })
        router.choose(FIREFOX) { busy }
        assertTrue(router.current.value.builtIn)
    }

    @Test fun stateCanBeCheckedWithoutChangingBrowserOrOpeningWindow() = runBlocking {
        reply = BrowserLink.NOT_PAIRED
        assertEquals(BrowserLink.NOT_PAIRED.message, router.checkStatus())
        assertTrue(router.current.value.builtIn)
        assertEquals(listOf("status"), calls)
        assertTrue(saved.isEmpty())
    }
}

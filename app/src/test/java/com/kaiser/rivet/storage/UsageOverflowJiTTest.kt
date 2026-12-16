package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentUsage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class UsageOverflowJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var sessions: CodingSessions
    private lateinit var id: String

    @Before fun reset() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        sessions = CodingSessions(app)
        id = sessions.create(null).id!!
    }

    private suspend fun save(turn: String, usage: AgentUsage?) =
        sessions.recordUsage(id, turn, "provider", "model", usage)

    @Test fun inputAndContextOverflowDoNotHideLatestTitleOrWorkerOutput() = runBlocking {
        save("turn", AgentUsage(Long.MAX_VALUE, 2))
        save("title-1", AgentUsage(1, 3))
        save("worker-1", AgentUsage(1, 5))
        save("worker-2", null)
        val totals = CodingSessions(app).usage(id)
        assertNull(totals.reportedInputTokens)
        assertNull(totals.contextInputTokens)
        assertEquals(10L, totals.reportedOutputTokens)
        assertEquals(3, totals.reportedRequests)
        assertEquals(1, totals.unknownRequests)
        assertEquals(1, totals.titleRequests)
        assertTrue(totals.latestIsTitle)
        assertEquals(AgentUsage(1, 3), totals.latestUsage)
    }

    @Test fun outputAndTotalOverflowPreserveExactInputIncludingLongMax() = runBlocking {
        save("turn", AgentUsage(Long.MAX_VALUE, Long.MAX_VALUE, totalTokens = Long.MAX_VALUE))
        save("turn2", AgentUsage(0, 1, totalTokens = 1))
        val totals = sessions.usage(id)
        assertNull(totals.reportedOutputTokens)
        assertNull(totals.totalTokens)
        assertEquals(Long.MAX_VALUE, totals.reportedInputTokens)
        assertEquals(Long.MAX_VALUE, totals.contextInputTokens)
        assertEquals(0L, totals.latestInputTokens)
    }

    @Test fun extraFieldsOverflowIndividuallyWithoutRoundingOrResumingTheSum() = runBlocking {
        save("turn", AgentUsage(10, 2, Long.MAX_VALUE, Long.MAX_VALUE, 10, Long.MAX_VALUE))
        save("turn2", AgentUsage(5, 1, 1, 1, 4, 1))
        save("turn3", AgentUsage(5, 1, 1, 1, 4, 1))
        val totals = sessions.usage(id)
        assertNull(totals.cacheReadTokens)
        assertNull(totals.cacheCreationTokens)
        assertNull(totals.reasoningTokens)
        assertEquals(20L, totals.contextInputTokens)
        assertEquals(18L, totals.totalTokens)
    }

    @Test fun compactionIsAnIndependentSubsetAndKeepsUnknownCounts() = runBlocking {
        save("turn", AgentUsage(1, 4, 1))
        save("compaction-1", AgentUsage(Long.MAX_VALUE, 2, Long.MAX_VALUE, 0, Long.MAX_VALUE, 0))
        save("compaction-2", null)
        save("compaction-3", AgentUsage(1, 3, 0, 0, 1, 1))
        val totals = sessions.usage(id)
        assertNull(totals.reportedInputTokens)
        assertNull(totals.cacheReadTokens)
        assertNull(totals.totalTokens)
        assertEquals(9L, totals.reportedOutputTokens)
        assertTrue(totals.latestIsCompaction)
        assertEquals(3, totals.compactionRequests)
        assertEquals(1, totals.compactionUnknownRequests)
        assertEquals(AgentUsage(null, 5, Long.MAX_VALUE, 0, null, 1), totals.compaction)
    }
}

package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.CacheObservation
import com.kaiser.rivet.provider.CacheOutcome
import com.kaiser.rivet.provider.PlanReceipt
import com.kaiser.rivet.provider.PlanTerminal
import com.kaiser.rivet.provider.RequestPurpose
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
class SessionCacheCoverageTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var sessions: CodingSessions
    private lateinit var id: String

    @Before fun reset() = runBlocking {
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
        sessions = CodingSessions(app)
        id = sessions.load().id!!
    }

    private fun pair(input: Long, read: Long, written: Long? = null) =
        CacheObservation(CacheOutcome.Complete, input, read, written)

    private suspend fun begin(chat: String = id) = checkNotNull(sessions.beginCacheAttempt(chat))
    private suspend fun coverage(chat: String = id) = checkNotNull(sessions.cacheCoverage(chat))

    private suspend fun post(
        facts: CacheObservation?, chat: String = id, status: Int? = 200, sends: Int = 1,
    ) = sessions.finishCacheAttempt(begin(chat), sends, status, facts)

    @Test fun collisionsInSavedRowsCannotCreateAnInputReadProof() = runBlocking {
        suspend fun sample(vararg reads: Long?): Pair<SessionUsage, SessionCacheCoverage> {
            val chat = sessions.create(null).id!!
            for (read in reads) {
                sessions.recordUsage(chat, "turn", "p", "m", AgentUsage(100, 1, read))
                post(if (read == null) CacheObservation(CacheOutcome.Missing, 100) else pair(100, read), chat)
            }
            return sessions.usage(chat) to coverage(chat)
        }
        val zero = sample(0, 80, 60)
        val absent = sample(null, 80, 60)
        assertEquals(zero.first, absent.first)
        assertEquals(140L to 300L, zero.second.readInputPair)
        assertNull(absent.second.readInputPair)
        assertEquals(1L, absent.second.missing)
        assertEquals(300L, absent.second.input.sum)
        assertEquals(2L, absent.second.read.reported)

        val valid = sample(100, 70, 60)
        val impossible = sample(101, 69, 60)
        assertEquals(valid.first, impossible.first)
        assertEquals(230L to 300L, valid.second.readInputPair)
        assertNull(impossible.second.readInputPair)
        assertEquals(1L, impossible.second.invalid)
    }

    @Test fun pendingAttemptKeepsThePreviousVerifiedRatioUntilNewNumbersArrive() = runBlocking {
        post(pair(1_000, 960))
        assertEquals(ChatCacheReading(96, recordedOnly = false), sessions.cacheReading(id).first())
        val pending = begin()
        assertEquals(ChatCacheReading(96, recordedOnly = false), sessions.cacheReading(id).first())
        sessions.finishCacheAttempt(pending, 1, 200, pair(500, 100))
        assertEquals(ChatCacheReading(70, recordedOnly = false), sessions.cacheReading(id).first())

        val fresh = sessions.create(null).id!!
        begin(fresh)
        assertNull("a first turn with no previous ratio stays blank", sessions.cacheReading(fresh).first())
    }

    @Test fun weightedEvidenceSurvivesSwitchCompactionAndReopenWithoutBillingAPlanRowTwice() = runBlocking {
        val messages = listOf(AgentMessage.user("old"), AgentMessage.assistant("done"), AgentMessage.user("new"))
        sessions.save(messages, false, id)
        val usage = AgentUsage(10_000, 50, 0)
        post(pair(10_000, 0))
        sessions.recordUsage(id, "worker-1", "plan", "first", usage)
        sessions.recordPlanReceipt(id, PlanReceipt(1, 1, 0, 0, RequestPurpose.Conversation,
            PlanTerminal.Completed, usage), worker = true)
        assertEquals(0L to 10_000L, coverage().readInputPair)
        sessions.compact(messages, messages.takeLast(1), "Done.", null, id)
        val chat = sessions.create(null).id!!
        sessions.setModelSelection(id, SessionModelSelection("second", "another"))
        post(pair(990_000, 960_000, 10))
        post(pair(100, 5), chat)
        val reopened = CodingSessions(app)
        val facts = checkNotNull(reopened.cacheCoverage(id))
        assertEquals(2L, facts.posts)
        assertEquals(2L, facts.paired)
        assertEquals(960_000L to 1_000_000L, facts.readInputPair)
        assertEquals(1L, facts.written.reported)
        assertEquals(10L, facts.written.sum)
        assertEquals(5L to 100L, reopened.cacheCoverage(chat)?.readInputPair)
        assertEquals(1, reopened.usage(id).reportedRequests)
        assertEquals(1L, reopened.usage(id).plan?.posts)
    }

    @Test fun writesStayIndependentButCannotOverrunTheDisjointInput() = runBlocking {
        post(pair(0, 0))
        assertNull(coverage().readInputPair)
        assertNull(coverage().written.sum)
        post(pair(100, 80, 0))
        assertEquals(0L, coverage().written.sum)
        post(pair(100, 80, 10))
        assertEquals(160L to 200L, coverage().readInputPair)
        post(pair(100, 80, 21))
        post(pair(-1, 0))
        post(pair(1, -1))
        post(pair(1, 0, -1))
        post(CacheObservation(CacheOutcome.Complete, 100))
        assertEquals(5L, coverage().invalid)
        assertEquals(10L, coverage().written.sum)
        assertNull(coverage().readInputPair)
    }

    @Test fun noSendVersusUnknownTransportAndUnsuccessfulAttempts() = runBlocking {
        post(pair(1_000, 900))
        post(null, status = null, sends = 0)
        assertEquals(900L to 1_000L, coverage().readInputPair)
        post(CacheObservation(CacheOutcome.Missing, 9_000))
        assertNull(coverage().readInputPair)
        assertEquals(10_000L, coverage().input.sum)
        assertEquals(900L, coverage().read.sum)
        post(pair(100, 30), status = 429)
        post(pair(100, 30), status = null)
        post(pair(100, 30), sends = 2)
        post(null, sends = -1)
        post(null)
        post(CacheObservation(CacheOutcome.Unsupported))
        post(CacheObservation(CacheOutcome.Invalid, 100, 90))
        post(CacheObservation(CacheOutcome.Interrupted, 100, 90))
        val facts = coverage()
        assertEquals(10L, facts.posts)
        assertEquals(1L, facts.paired)
        assertEquals(1L, facts.gaps)
        assertEquals(1L, facts.rejected)
        assertEquals(1L, facts.unsupported)
        assertEquals(1L, facts.interrupted)
        assertEquals(1L, facts.invalid)
        assertEquals(1L, facts.missing)
        assertEquals(4L, facts.unknown)
        assertEquals(10_000L, facts.input.sum)
        assertNull(facts.readInputPair)
    }

    @Test fun secondWriterCannotClaimAnotherPendingAttemptOrCountADuplicate() = runBlocking {
        val second = CodingSessions(app)
        val tokens = List(8) { async { checkNotNull((if (it % 2 == 0) sessions else second).beginCacheAttempt(id)) } }
            .awaitAll()
        assertEquals(8, coverage().pendingCount)
        tokens.flatMap { token ->
            listOf(sessions, second).map { db -> async { db.finishCacheAttempt(token, 1, 200, pair(100, 5)) } }
        }.awaitAll()
        val facts = coverage()
        assertEquals(0, facts.pendingCount)
        assertEquals(8L, facts.posts)
        assertEquals(40L to 800L, facts.readInputPair)
    }

    @Test fun pendingSurvivesReopenButLateFinishCannotCrossClearOrDelete() = runBlocking {
        post(pair(100, 5))
        val old = begin()
        val second = CodingSessions(app)
        assertEquals(1, second.cacheCoverage(id)?.pendingCount)
        assertNull(second.cacheCoverage(id)?.readInputPair)
        second.clear(id)
        val fresh = begin()
        assertNotEquals(old.incarnation, fresh.incarnation)
        sessions.finishCacheAttempt(old, 1, 200, pair(100, 7))
        assertEquals(1, coverage().pendingCount)
        sessions.finishCacheAttempt(fresh, 1, 200, pair(100, 12))
        assertEquals(12L to 100L, coverage().readInputPair)
        val deleted = begin()
        val replacement = second.delete(id).id!!
        sessions.finishCacheAttempt(deleted, 1, 200, pair(100, 77))
        assertNull(sessions.beginCacheAttempt(id))
        assertNull(sessions.cacheCoverage(id))
        assertEquals(0L, coverage(replacement).posts)
        assertEquals(listOf(replacement), second.list().map { it.id })
    }

    @Test fun boundedPendingQueueNeverHealsByDroppingAnUnobservedSend() = runBlocking {
        val open = List(SessionCacheCoverage.MAX_PENDING) { begin() }
        assertNull(sessions.beginCacheAttempt(id))
        open.forEach { sessions.finishCacheAttempt(it, 0, null, null) }
        post(pair(100, 12))
        assertEquals(0, coverage().pendingCount)
        assertEquals(1L, coverage().gaps)
        assertNull(coverage().readInputPair)
    }

    @Test fun importedMissingAndCorruptMetadataCannotBecomeCompleteFromOneReply() = runBlocking {
        val messages = listOf(AgentMessage.user("old"))
        val worker = sessions.importSession(null, "Worker", messages, messages)
        post(pair(100, 9), worker)
        assertEquals(1L, coverage(worker).gaps)
        assertNull(coverage(worker).readInputPair)
        post(pair(100, 8))
        val original = coverage().encode(id)
        assertNull(SessionCacheCoverage.decode(worker, original))
        for (value in listOf("2:unknown", original.replace("\"sum\":100", "\"sum\":101"), "{}")) {
            sessions.withAlarmDatabase { db ->
                db.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, "cache-posts-$id"))
            }
            assertNull(sessions.cacheCoverage(id))
            assertNull(sessions.beginCacheAttempt(id))
        }
        sessions.withAlarmDatabase { it.delete("metadata", "key=?", arrayOf("cache-posts-$id")) }
        assertNull(sessions.beginCacheAttempt(id))
        assertNull(sessions.cacheCoverage(id))
        sessions.clear(id)
        post(pair(100, 8))
        assertEquals(8L to 100L, coverage().readInputPair)
    }

    @Test fun overflowIsStickyPerCounterAndCannotRoundAnInputReadProof() = runBlocking {
        post(pair(Long.MAX_VALUE, Long.MAX_VALUE, 0))
        assertEquals(Long.MAX_VALUE to Long.MAX_VALUE, coverage().readInputPair)
        post(pair(1, 1))
        post(pair(1, 0, 1))
        val facts = coverage()
        assertNull(facts.readInputPair)
        assertNull(facts.input.sum)
        assertEquals(3L, facts.input.reported)
        assertNull(facts.read.sum)
        assertEquals(1L, facts.written.sum)
        val (full, token) = SessionCacheCoverage(posts = Long.MAX_VALUE).begin(id)
        val exhausted = full.finish(checkNotNull(token), 1, 200, pair(1, 1))
        assertTrue(exhausted.countOverflow)
        assertNull(exhausted.readInputPair)
    }

    @Test fun beginTimeoutLeavesAnExclusionUntilAnExplicitClear() = runBlocking {
        post(pair(100, 90))
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val locked = async(Dispatchers.IO) {
            sessions.readAlarmDatabase {
                entered.complete(Unit)
                release.await(5, TimeUnit.SECONDS)
            }
        }
        entered.await()
        try {
            assertNull(withTimeoutOrNull(30L) { sessions.beginCacheAttempt(id) })
        } finally {
            release.countDown()
            locked.await()
        }
        assertNull(CodingSessions(app).cacheCoverage(id))
        sessions.clear(id)
        post(pair(100, 9))
        assertEquals(9L to 100L, coverage().readInputPair)
    }

    @Test fun concurrentNewGapIsNotRetiredByCleanupForAnEarlierOne() {
        val markers = CacheGapMarkers(app)
        markers.mark(id)
        val earlier = markers.marker(id)
        val other = CacheGapMarkers(app)
        other.mark(id)
        markers.retire(id, earlier)
        assertTrue(other.marker(id) != null)
        assertNotEquals(earlier, other.marker(id))
    }

    private suspend fun failUpdates(block: suspend () -> Unit) {
        sessions.withAlarmDatabase { db ->
            db.execSQL("CREATE TRIGGER no_receipt BEFORE UPDATE ON metadata " +
                "WHEN OLD.key LIKE 'cache-posts-%' BEGIN SELECT RAISE(ABORT, 'offline'); END")
        }
        try {
            block()
        } finally {
            sessions.withAlarmDatabase { it.execSQL("DROP TRIGGER no_receipt") }
        }
    }

    @Test fun telemetryFailureDoesNotBreakChatOrPermitAPartialProof() = runBlocking {
        post(pair(100, 90))
        failUpdates { assertNull(sessions.beginCacheAttempt(id)) }
        post(pair(100, 80))
        assertNull(CodingSessions(app).cacheCoverage(id))
        sessions.save(listOf(AgentMessage.user("still works")), false, id)
        sessions.clear(id)
        post(pair(100, 80))
        val lost = begin()
        failUpdates { sessions.finishCacheAttempt(lost, 1, 200, pair(100, 20)) }
        assertEquals(1, CodingSessions(app).cacheCoverage(id)?.pendingCount)
        assertNull(coverage().readInputPair)
    }
}

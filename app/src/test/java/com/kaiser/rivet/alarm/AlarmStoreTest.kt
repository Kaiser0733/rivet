package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db by lazy { CodingSessions(app) }
    private val jobs get() = checkNotNull(app.getSystemService(JobScheduler::class.java))
    private val platform get() = shadowOf(checkNotNull(app.getSystemService(AlarmManager::class.java)))
    private val alarms by lazy { AlarmStore(app, db) }
    private suspend fun ticket(): AlarmTicket {
        val session = checkNotNull(db.create(null).id)
        val route = ComposerRoutePin("fixture", "model", "key-revision")
        db.setModelSelection(session, SessionModelSelection(route.providerId, route.modelId))
        val permit = AlarmPermit(session, route, null, db.userPrompt(session).revision(), AutonomyMode.Ask)
        check(alarms.enable(permit))
        return AlarmTicket(permit, System.currentTimeMillis() + 3_600_000L,
            "UTC", "check notebook", "epoch", null, null)
    }

    @Test fun persistedNetworkJobAndInexactWakeRecoverWithoutRepeatingOrDuplicating() = runBlocking<Unit> {
        val ticket = ticket()
        assertNull(alarms.arm(ticket))
        assertNull(alarms.arm(ticket))
        val job = jobs.allPendingJobs.single()
        assertEquals(ticket.jobId, job.id)
        assertTrue(job.isPersisted)
        assertFalse(job.isPeriodic)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
        assertEquals(ticket.due, platform.scheduledAlarms.single().triggerAtMs)
        jobs.cancelAll()
        val trigger = platform.scheduledAlarms.single().operation
        checkNotNull(app.getSystemService(AlarmManager::class.java)).cancel(checkNotNull(trigger))
        val reopened = AlarmStore(app, CodingSessions(app))
        reopened.reconcile()
        reopened.reconcile()
        assertEquals(ticket.jobId, jobs.allPendingJobs.single().id)
        assertEquals(ticket.due, platform.scheduledAlarms.single().triggerAtMs)
        assertTrue(reopened.cancel(ticket))
        assertFalse(alarms.cancel(ticket))
        alarms.reconcile()
        assertTrue(jobs.allPendingJobs.isEmpty())
        assertTrue(platform.scheduledAlarms.isEmpty())
        assertTrue(alarms.pending().isEmpty())
    }

    @Test fun armFailureDoesNotLeaveAPromiseOrConsumeABudgetSlot() = runBlocking<Unit> {
        val ticket = ticket()
        val refused = AlarmStore(db, object : AlarmScheduler {
            override fun schedule(ticket: AlarmTicket, replace: Boolean) = false
            override fun cancel(ticket: AlarmTicket, includeJob: Boolean) = Unit
        })
        assertNotNull(refused.arm(ticket))
        assertTrue(alarms.pending().isEmpty())
        assertNull(alarms.arm(ticket))
    }

    @Test fun onePendingPerChatAndRateSurvivesCancellationAndReopen() = runBlocking<Unit> {
        val basis = ticket()
        val other = ticket()
        repeat(4) {
            val next = basis.copy(id = UUID.randomUUID().toString())
            val store = AlarmStore(app, CodingSessions(app))
            assertNull(store.arm(next))
            assertNotNull(store.arm(basis))
            assertTrue(alarms.cancel(next))
        }
        assertTrue(checkNotNull(alarms.arm(basis)).contains("24-hour"))
        assertNull(alarms.arm(other))
        assertFalse(alarms.cancel(other.copy(id = basis.id)))
    }

    @Test fun sessionChangesDeleteAuthorityEvenIfAnOldCallbackSurvives() = runBlocking<Unit> {
        suspend fun checkRevoked(change: suspend (String) -> Unit) {
            val next = ticket()
            assertNull(alarms.arm(next))
            change(next.session)
            assertNull(alarms.read(next.session))
            assertNotNull(alarms.arm(next))
        }
        checkRevoked { db.setModelSelection(it, SessionModelSelection("fixture", "changed")) }
        checkRevoked { db.setWorkspace(it, "content://changed/project") }
        checkRevoked { db.setUserPrompt(it, UserPromptChoice(UserPromptMode.Blank)) }
        checkRevoked { db.clear(it) }
        checkRevoked { db.delete(it) }
    }

    @Test fun earlyAndUncommittedAppendsDoNotClaimThenExactlyOneDurableObservationWins() = runBlocking<Unit> {
        val next = ticket()
        assertNull(alarms.arm(next))
        val event = next.event(next.due)
        val real = AgentMessage.user("Check a notebook after the wait")
        db.save(listOf(real), false, next.session)
        assertTrue(runCatching { db.save(listOf(real, event), true, next.session, alarm = next) }.isFailure)
        assertEquals(next, alarms.pending().single())
        val due = next.makeDue(db)
        assertTrue(runCatching { db.save(listOf(event), true, next.session, alarm = due) }.isFailure)
        assertEquals(due, alarms.pending().single())
        val wins = coroutineScope {
            (1..5).map {
                async {
                    runCatching {
                        CodingSessions(app).save(listOf(real, due.event(System.currentTimeMillis())), true,
                            next.session, alarm = due)
                    }.isSuccess
                }
            }.awaitAll().count { it }
        }
        assertEquals(1, wins)
        assertFalse(alarms.cancel(due))
        assertEquals(AlarmPhase.Claimed, alarms.read(due.session)?.phase)
        assertTrue(AlarmStore(app, CodingSessions(app)).pending().isEmpty())
        assertEquals(1, db.load(due.session).messages.count { it.internalContext?.kind == ALARM_CONTEXT })
    }
}

// Advance the stored target without advancing the OS clock or substituting the production callback.
internal suspend fun AlarmTicket.makeDue(db: CodingSessions, late: Long = 2 * 3_600_000L): AlarmTicket {
    val changed = copy(due = System.currentTimeMillis() - late)
    db.withAlarmDatabase { sql ->
        val key = "model-alarm/$session"
        val saved = sql.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf(key)).use {
            check(it.moveToFirst())
            kotlinx.serialization.json.Json.decodeFromString(AlarmSlot.serializer(), it.getString(0))
        }
        check(saved.pending == this)
        val value = kotlinx.serialization.json.Json.encodeToString(AlarmSlot.serializer(), saved.copy(ticket = changed))
        sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(value, key))
    }
    return changed
}

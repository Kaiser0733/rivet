package com.kaiser.rivet.alarm

import android.app.Application
import android.app.job.JobParameters
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.storage.CodingSessions
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock

// A callback may reach a cold app on time and then wait for a DB lock.
// Do not confuse callback time, the observed local completion, and the user's return.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmRecentsTimingJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val trace get() = app.getSharedPreferences("alarm-check", Context.MODE_PRIVATE)

    @Before @Suppress("DEPRECATION")
    fun testBuild() {
        val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
        pkg.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.kaiser.rivet.ALARM_TRIAL", true) }
        shadowOf(app.packageManager).installPackage(pkg)
    }

    private suspend fun hidden(db: CodingSessions, late: Long): AlarmTicket {
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        AlarmTrial.visible(app, false)
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late)
        check(trace.edit().putLong("hidden", due.due - 1_000L).commit())
        return due
    }

    @Test fun timerTimeIsRecordedOnEntryNotAfterWaitingForTheDatabase() = heldDatabase(timer = true)

    @Test fun jobTimeIsRecordedOnEntryNotAfterWaitingForTheDatabase() = heldDatabase(timer = false)

    private fun heldDatabase(timer: Boolean) = alarmProcessFixture {
        val db = SessionRunRegistry.forApplication(app).sessions
        val due = hidden(db, 0L)
        val service = if (timer) null else Robolectric.buildService(ModelAlarmJob::class.java).create()
        try {
            coroutineScope {
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val holding = async(Dispatchers.IO) {
                    db.withAlarmDatabase {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                }
                val entryLimit = try {
                    check(entered.await(5, TimeUnit.SECONDS))
                    if (timer) {
                        ModelAlarmReceiver().onReceive(app,
                            Intent(AndroidAlarmScheduler.WAKE, Uri.parse("rivet-alarm:${due.id}")))
                    } else {
                        val params = Shadow.newInstanceOf(JobParameters::class.java)
                        val extras = PersistableBundle().apply { putString(AndroidAlarmScheduler.ID, due.id) }
                        for ((field, value) in listOf("jobId" to due.jobId, "extras" to extras)) {
                            JobParameters::class.java.getDeclaredField(field).apply { isAccessible = true }.set(params, value)
                        }
                        assertTrue(checkNotNull(service).get().onStartJob(params))
                    }
                    System.currentTimeMillis().also { before ->
                        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
                        withTimeout(2_000L) { while (System.currentTimeMillis() <= before) delay(5) }
                    }
                } finally {
                    release.countDown()
                }
                holding.await()
                val store = AlarmStore(app, db)
                withTimeout(10_000L) { while (store.trial()?.phase != AlarmPhase.Completed) delay(10) }
                val result = checkNotNull(store.trial()).result
                val entry = trace.getLong("callback", 0L)
                assertTrue("Callback was stamped only after DB release: $entry > $entryLimit",
                    entry in due.due..entryLimit)
                assertTrue(result, result.startsWith("PASS") && "ms after callback" in result)
                assertFalse(runAlarm(app, due.id, due.jobId) { error("duplicate delivery") })
                assertEquals(1, db.load(due.session).messages.count { it.text == AlarmTrial.REPLY })
            }
        } finally {
            service?.destroy()
        }
    }

    @Test fun aCallbackAt149SecondsCannotGetCreditOrBeBlamedOnReplyWork() = alarmProcessFixture {
        val db = CodingSessions(app)
        val due = hidden(db, 149_000L)
        assertFalse(runAlarm(app, due.id, due.jobId))
        val saved = checkNotNull(AlarmStore(app, db).trial())
        assertEquals(AlarmPhase.Completed, saved.phase)
        assertTrue(saved.result, saved.result.startsWith("Inconclusive · callback outside"))
        assertTrue(saved.result, "1 local reply · 0 API calls" in saved.result)
        assertFalse(runAlarm(app, due.id, due.jobId) { error("late replay") })
        assertEquals(1, db.load(due.session).messages.count { it.text == AlarmTrial.REPLY })
    }

    @Test fun measuredOsLatenessStaysVisibleEvenIfTheAppIsReopened() = alarmProcessFixture {
        val db = CodingSessions(app)
        val due = hidden(db, 140_000L)
        AlarmTrial.visible(app, true)
        assertFalse(runAlarm(app, due.id, due.jobId, fromTimer = true))
        val result = checkNotNull(AlarmStore(app, db).trial()).result
        assertTrue(result, result.startsWith("Inconclusive · callback outside"))
        assertTrue(result, "Android timer +" in result && "armed=" in result)
    }

    @Test fun anOnTimeCallbackWithoutAReplyExpiresAndCannotBeCalledWaitingForever() = alarmProcessFixture {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3))
        val due = hidden(CodingSessions(app), 149_000L)
        check(trace.edit().putLong("callback", due.due + 1_000L)
            .putLong("callbackElapsed", SystemClock.elapsedRealtime() - 148_000L).commit())
        val pending = AlarmTrial.pendingStatus(app, due)
        assertTrue(pending, pending.startsWith("Inconclusive") && "callback in time" in pending)
        val late = AlarmTrial.result(app, due)
        assertTrue(late, late.startsWith("Inconclusive · callback in time, reply outside"))
    }

    @Test fun rollbackCannotTurnA149SecondCompletionIntoAPass() = alarmProcessFixture {
        // Simulate a wall-clock rollback while Android's elapsed time continues through sleep.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3))
        val due = hidden(CodingSessions(app), 1_000L)
        val elapsed = SystemClock.elapsedRealtime()
        check(trace.edit().putLong("bootWall", due.due - (elapsed - 149_000L))
            .putLong("callback", due.due).putLong("callbackElapsed", elapsed - 149_000L).commit())
        val status = AlarmTrial.result(app, due)
        assertTrue(status, status.startsWith("Inconclusive"))
    }

    @Test fun aRebootedElapsedClockCannotCertifyAnOffscreenReply() = alarmProcessFixture {
        val due = hidden(CodingSessions(app), 1_000L)
        val oldUptime = SystemClock.elapsedRealtime() + 300_000L
        check(trace.edit().putLong("bootWall", due.due - oldUptime)
            .putLong("callback", due.due).putLong("callbackElapsed", oldUptime).commit())
        assertTrue(AlarmTrial.pendingStatus(app, due).startsWith("Inconclusive"))
        val status = AlarmTrial.result(app, due)
        assertTrue(status, status.startsWith("Inconclusive") && "ms after callback" !in status)
    }

    @Test fun theOfflineCheckNeverRebuildsAndPublishesTheRealChatSidebar() = alarmProcessFixture {
        val registry = SessionRunRegistry.forApplication(app)
        val db = registry.sessions
        val normal = checkNotNull(db.create(null).id)
        db.save(listOf(AgentMessage.user("Unrelated chat")), false, normal)
        val due = hidden(db, 0L)
        assertNull(registry.history.value)
        assertFalse(runAlarm(app, due.id, due.jobId, registry))
        assertEquals(AlarmPhase.Completed, AlarmStore(app, db).trial()?.phase)
        assertNull("Hidden probe published real chat history", registry.history.value)
        assertEquals(normal, db.load().id)
    }

    @Test fun aNonemptyCheckChatCannotDispatchAProbe() = alarmProcessFixture {
        val db = CodingSessions(app)
        val due = hidden(db, 0L)
        val message = AgentMessage.user("Not an empty check")
        db.save(listOf(message), false, due.session)
        assertFalse(runAlarm(app, due.id, due.jobId, network = { error("Network checked") }))
        assertEquals(AlarmPhase.Blocked, AlarmStore(app, db).trial()?.phase)
        assertEquals(listOf(message), db.load(due.session).messages)
    }

    @Test fun anInterruptedClaimCannotReplayOrWarnOfAChargeForAnOfflineProbe() = alarmProcessFixture {
        val db = CodingSessions(app)
        val due = hidden(db, 0L)
        db.save(listOf(due.event(System.currentTimeMillis())), true, due.session, alarm = due)
        val claimed = checkNotNull(AlarmStore(app, db).trial())
        assertEquals(AlarmPhase.Claimed, claimed.phase)
        // Keep the real claim and observation, but simulate a cold start in another process.
        db.withAlarmDatabase { sql ->
            val prior = Json.encodeToString(AlarmSlot.serializer(), claimed.copy(process = "previous-process"))
            sql.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(prior, "model-alarm/${due.session}"))
        }
        val reopened = AlarmStore(app, CodingSessions(app))
        reopened.reconcile()
        val status = checkNotNull(reopened.trial())
        assertEquals(AlarmPhase.Unknown, status.phase)
        assertTrue(status.result, status.result.startsWith("Inconclusive") &&
            "0 API calls" in status.result && "billed" !in status.result)
        assertFalse(runAlarm(app, due.id, due.jobId) { error("replayed after claim") })
        assertTrue(db.loadForAlarm(due.session).messages.none { it.text == AlarmTrial.REPLY })
    }

    @Test fun aCancelledSignalCannotCreateCallbackEvidenceForANewTrial() = alarmProcessFixture {
        val db = CodingSessions(app)
        val old = hidden(db, 149_000L)
        assertTrue(AlarmStore(app, db).cancel(old))
        val current = hidden(db, 0L)
        assertFalse(runAlarm(app, old.id, old.jobId, fromTimer = true) { error("stale wake replayed") })
        assertEquals(current, AlarmStore(app, db).trial()?.pending)
        assertFalse(trace.contains("callback"))
        assertTrue(db.load(current.session).messages.isEmpty())
    }
}

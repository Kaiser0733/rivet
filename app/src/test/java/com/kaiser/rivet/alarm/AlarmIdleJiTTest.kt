package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Intent
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmIdleJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val signals get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val jobs get() = app.getSystemService(JobScheduler::class.java).allPendingJobs

    @Test fun networkWakeHasADueDeadlineEvenWithoutExactAccess() = runBlocking<Unit> {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        pending("16:55")
        val job = jobs.single()
        assertEquals(60_000L, job.maxExecutionDelayMillis - job.minLatencyMillis)
        assertTrue(signals.single().windowLengthMs != 0L)
    }

    @Test fun grantedAlarmUsesAnExactIdleSignalAndOneNetworkJob() = runBlocking<Unit> {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val ticket = pending("16:55")
        val signal = signals.single()
        assertEquals(0L, signal.windowLengthMs)
        assertTrue(signal.isAllowWhileIdle)
        assertEquals(ticket.due, signal.triggerAtMs)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, jobs.single().networkType)
    }

    @Test fun twoExistingTicketsSurviveReopenAndGrantWithoutDuplication() = runBlocking<Unit> {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val prior = listOf(pending("11:45"), pending("16:55"))
        CodingSessions(app).withAlarmDatabase { db ->
            for (ticket in prior) {
                val key = "model-alarm/${ticket.session}"
                val legacy = db.rawQuery("SELECT value FROM metadata WHERE key=?", arrayOf(key)).use {
                    check(it.moveToFirst())
                    JsonObject(Json.parseToJsonElement(it.getString(0)).jsonObject - "receipt")
                }
                db.execSQL("UPDATE metadata SET value=? WHERE key=?", arrayOf(legacy.toString(), key))
            }
        }
        val reopened = AlarmStore(app, CodingSessions(app))
        reopened.reconcile()
        assertEquals(2, signals.size)
        assertTrue(signals.all { it.windowLengthMs != 0L && it.isAllowWhileIdle })
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ModelAlarmReceiver().onReceive(app, Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        withTimeout(4_000) { while (signals.count { it.windowLengthMs == 0L } != 2) delay(10) }
        assertEquals(prior.toSet(), reopened.pending().toSet())
        assertEquals(prior.map { it.jobId }.sorted(), jobs.map { it.id }.sorted())
        assertEquals(prior.map { it.due }.sorted(), signals.map { it.triggerAtMs }.sorted())
    }

    private suspend fun pending(time: String): AlarmTicket {
        val db = CodingSessions(app)
        val alarms = AlarmStore(app, db)
        val session = checkNotNull(db.create(null).id)
        val route = ComposerRoutePin("fixture", "model", "revision")
        db.setModelSelection(session, SessionModelSelection(route.providerId, route.modelId))
        val permit = AlarmPermit(session, route, null, db.userPrompt(session).revision(), AutonomyMode.Ask)
        check(alarms.enable(permit))
        val zone = ZoneId.of("Asia/Kolkata")
        val due = checkNotNull(AlarmTime.parse(time, System.currentTimeMillis() + 60_000, zone))
        return AlarmTicket(permit, due, zone.id, "Check notebook", "access", null, null).also {
            assertNull(alarms.arm(it))
        }
    }
}

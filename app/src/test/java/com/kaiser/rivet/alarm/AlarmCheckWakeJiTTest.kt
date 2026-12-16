package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmCheckWakeJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before @Suppress("DEPRECATION")
    fun testBuild() {
        val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
        pkg.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.kaiser.rivet.ALARM_TRIAL", true) }
        shadowOf(app.packageManager).installPackage(pkg)
    }

    @Test fun homeTimerCompletesOffscreenWithoutWaitingForTheBatchedJob() = checkTimer(cold = false)

    @Test fun afterTaskRemovalTimerLoadsTheSavedCheckWithoutAVisibleChat() = checkTimer(cold = true)

    @Suppress("DEPRECATION")
    private fun checkTimer(cold: Boolean) = alarmProcessFixture {
        val db = if (cold) CodingSessions(app) else SessionRunRegistry.forApplication(app).sessions
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        val ticket = checkNotNull(store.trial()?.pending)
        val signal = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .single { it.triggerAtMs == ticket.due }.operation
        val intent = shadowOf(signal).savedIntent
        assertEquals("rivet-alarm:${ticket.id}", intent.dataString)
        AlarmTrial.visible(app, false)
        ticket.makeDue(db, late = 0L)

        // Withhold JobService: on a restricted phone this may be the only callback before return.
        val receiver = ModelAlarmReceiver()
        receiver.onReceive(app, intent)
        val reopened = CodingSessions(app)
        val saved = AlarmStore(app, reopened)
        val done = withTimeoutOrNull(5_000L) {
            while (saved.trial()?.phase != AlarmPhase.Completed) delay(10)
            saved.trial()
        }
        assertNotNull("Timer arrived offscreen but left the trial at ${saved.trial()?.phase}", done)
        AlarmTrial.visible(app, true)
        val row = checkNotNull(saved.trial())
        assertTrue(row.result, row.result.startsWith("PASS · offscreen reply before reopening"))
        assertTrue(row.result, "timer" in row.result)
        assertTrue(row.result, "1 local reply · 0 API calls" in row.result)
        receiver.onReceive(app, intent)
        assertFalse(runAlarm(app, ticket.id, ticket.jobId) { error("A second wake ran") })
        val messages = reopened.load(ticket.session).messages
        assertEquals(1, messages.count { it.internalContext?.kind == ALARM_CONTEXT })
        assertEquals(1, messages.count { it.text == AlarmTrial.REPLY })
        assertEquals(row, saved.trial())
    }

    @Test fun aTransientReturnBeforeTheTargetDoesNotPoisonTheLastOffscreenInterval() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        AlarmTrial.visible(app, false)
        AlarmTrial.visible(app, true)
        AlarmTrial.visible(app, false)
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late = 0L)
        assertFalse(runAlarm(app, due.id, due.jobId))
        val row = checkNotNull(store.trial())
        assertTrue(row.result, row.result.startsWith("PASS · offscreen"))
        assertTrue(row.result, "job" in row.result)
    }

    @Test fun callbackAfterTheTwoMinuteWindowCannotPassEvenIfStillHidden() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        AlarmTrial.visible(app, false)
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late = 125_000L)
        val prefs = app.getSharedPreferences("alarm-check", Context.MODE_PRIVATE)
        check(prefs.edit().putLong("hidden", due.due - 5_000L).commit())
        assertFalse(runAlarm(app, due.id, due.jobId))
        val row = checkNotNull(store.trial())
        assertTrue(row.result, "Inconclusive" in row.result && "window" in row.result)
        assertEquals(1, db.load(due.session).messages.count { it.text == AlarmTrial.REPLY })
    }

    @Test fun aWrongTokenOrCancelledTimerNeverRunsTheCurrentProbe() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        AlarmTrial.visible(app, false)
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late = 0L)
        val receiver = ModelAlarmReceiver()
        fun send(id: String) = receiver.onReceive(app,
            Intent(AndroidAlarmScheduler.WAKE, Uri.parse("rivet-alarm:$id")))
        send("stale")
        assertTrue(store.cancel(due))
        send(due.id)
        assertFalse(runAlarm(app, due.id, due.jobId) { error("Cancelled probe ran") })
        assertEquals(AlarmPhase.Cancelled, store.trial()?.phase)
        assertTrue(db.load(due.session).messages.isEmpty())
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }
}

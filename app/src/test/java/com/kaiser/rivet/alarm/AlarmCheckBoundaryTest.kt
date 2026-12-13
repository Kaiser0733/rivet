package com.kaiser.rivet.alarm

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeout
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
class AlarmCheckBoundaryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val trace get() = app.getSharedPreferences("alarm-check", Context.MODE_PRIVATE)

    @Before @Suppress("DEPRECATION")
    fun testBuild() {
        val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
        pkg.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.kaiser.rivet.ALARM_TRIAL", true) }
        shadowOf(app.packageManager).installPackage(pkg)
    }

    private suspend fun send(id: String) {
        val scope = checkNotNull(SessionRunRegistry.forApplication(app).scope.coroutineContext[Job])
        val existing = scope.children.toSet()
        ModelAlarmReceiver().onReceive(app, Intent(AndroidAlarmScheduler.WAKE, Uri.parse("rivet-alarm:$id")))
        withTimeout(12_000L) { scope.children.filter { it !in existing }.toList().joinAll() }
    }

    @Test fun earlyAndStaleSignalsLeaveThePendingCheckAlone() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        AlarmTrial.visible(app, false)
        AlarmTrial.visible(app, true)
        assertTrue(trace.all.isEmpty())
        assertNull(AlarmTrial.start(app, db, store))
        val original = checkNotNull(store.trial()?.pending)
        AlarmTrial.visible(app, false)
        send(original.id)
        assertEquals(original, store.trial()?.pending)
        val due = original.makeDue(db, late = 0L)
        send("stale")
        assertEquals(due, store.trial()?.pending)
        assertFalse(trace.contains("callback"))
        assertTrue(db.load(due.session).messages.isEmpty())
    }

    @Test fun missingTraceDoesNotTurnARealLocalReplyIntoAnOffscreenPass() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        AlarmTrial.visible(app, false)
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late = 0L)
        check(trace.edit().clear().commit())
        assertFalse(runAlarm(app, due.id, due.jobId))
        val row = checkNotNull(store.trial())
        assertEquals(AlarmPhase.Completed, row.phase)
        assertTrue(row.result, row.result.startsWith("Inconclusive"))
        assertEquals(1, db.load(due.session).messages.count { it.text == AlarmTrial.REPLY })
    }

    @Test fun leavingAfterTargetCannotEraseAReopen() = alarmProcessFixture {
        val db = CodingSessions(app)
        val store = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, store))
        val due = checkNotNull(store.trial()?.pending).makeDue(db, late = 1_000L)
        check(trace.edit().putLong("hidden", due.due - 5_000L).commit())
        AlarmTrial.visible(app, true)
        AlarmTrial.visible(app, false)
        assertFalse(runAlarm(app, due.id, due.jobId))
        val row = checkNotNull(store.trial())
        assertEquals(AlarmPhase.Completed, row.phase)
        assertTrue(row.result, row.result.startsWith("Inconclusive"))
    }
}

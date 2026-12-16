package com.kaiser.rivet.alarm

import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PersistableBundle
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService
import org.robolectric.shadows.ShadowPackageManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmJobServiceTest {
    @Test fun onlyTheRightAndroidCallbackResumesAClosedLocalCheck() = alarmProcessFixture {
        val app = RuntimeEnvironment.getApplication()
        val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
        pkg.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.kaiser.rivet.ALARM_TRIAL", true) }
        Shadow.extract<ShadowPackageManager>(app.packageManager).installPackage(pkg)
        val db = CodingSessions(app)
        val alarms = AlarmStore(app, db)
        assertNull(AlarmTrial.start(app, db, alarms))
        val original = checkNotNull(alarms.trial()?.pending)
        val scheduled = checkNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(original.jobId))
        assertEquals(ModelAlarmJob::class.java.name, scheduled.service.className)
        AlarmTrial.visible(app, false)
        original.makeDue(db, late = 0L)

        suspend fun deliver(extras: PersistableBundle) {
            val params = Shadow.newInstanceOf(JobParameters::class.java)
            // JobParameters has no public constructor. Supply only the two fields Android dispatches here.
            for ((field, value) in listOf("jobId" to scheduled.id, "extras" to extras)) {
                JobParameters::class.java.getDeclaredField(field).apply { isAccessible = true }.set(params, value)
            }
            val service = Robolectric.buildService(ModelAlarmJob::class.java).create()
            try {
                val callbacks = Shadow.extract<ShadowJobService>(service.get())
                assertTrue(service.get().onStartJob(params))
                withTimeout(15_000) { while (!callbacks.getIsJobFinished()) delay(10) }
                assertFalse(callbacks.getIsRescheduleNeeded())
            } finally {
                service.destroy()
            }
        }

        deliver(PersistableBundle().apply { putString(AndroidAlarmScheduler.ID, "stale") })
        assertEquals(AlarmPhase.Pending, alarms.trial()?.phase)
        deliver(scheduled.extras)
        val result = checkNotNull(alarms.trial())
        assertEquals(result.result, AlarmPhase.Completed, result.phase)
        assertTrue(result.result.startsWith("PASS"))
        deliver(scheduled.extras)
        val reopened = CodingSessions(app)
        assertEquals(1, reopened.load(original.session).messages.count { it.text == AlarmTrial.REPLY })
        assertTrue(reopened.list().none { it.id == original.session })
    }
}

// Robolectric resets Android between tests but keeps our process singleton. A real process
// restart gets a new registry; a previous fixture's canceled scope must never own a callback.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun alarmProcessFixture(block: suspend () -> Unit) = runBlocking<Unit> {
    val slot = SessionRunRegistry::class.java.getDeclaredField("applicationRegistry").apply { isAccessible = true }
    val previous = slot.get(null)
    slot.set(null, null)
    Dispatchers.setMain(Dispatchers.Unconfined)
    try {
        block()
    } finally {
        val fixture = slot.get(null) as SessionRunRegistry?
        slot.set(null, previous)
        try {
            fixture?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        } finally {
            Dispatchers.resetMain()
        }
    }
}

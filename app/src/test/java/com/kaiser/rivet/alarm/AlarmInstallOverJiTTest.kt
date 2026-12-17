package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.Service
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowJobScheduler

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmInstallOverJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db by lazy { CodingSessions(app) }
    private val store by lazy { AlarmStore(app, db) }
    private val jobs get() = app.getSystemService(JobScheduler::class.java)
    private val manager get() = app.getSystemService(AlarmManager::class.java)
    private val timers get() = shadowOf(manager).scheduledAlarms

    private suspend fun setAlarm(): AlarmTicket {
        val id = checkNotNull(db.create(null).id)
        val route = ComposerRoutePin("offline-fixture", "model", "key-revision")
        db.setModelSelection(id, SessionModelSelection(route.providerId, route.modelId))
        val permit = AlarmPermit(id, route, null, db.userPrompt(id).revision(), AutonomyMode.Ask)
        assertTrue(store.enable(permit))
        val ticket = AlarmTicket(permit, System.currentTimeMillis() + 3_600_000, "UTC",
            "private fixture note", "access", null, null)
        assertNull(store.arm(ticket))
        return ticket
    }

    private fun loseOsRegistrations(ticket: AlarmTicket) {
        assertEquals(ticket.jobId, jobs.getPendingJob(ticket.jobId)?.id)
        assertTrue(timers.any { it.triggerAtMs == ticket.due })
        AndroidAlarmScheduler(app).cancel(ticket)
        assertNull(jobs.getPendingJob(ticket.jobId))
        assertTrue(timers.none { it.triggerAtMs == ticket.due })
    }

    private fun replacePackage() {
        ModelAlarmReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
    }

    private suspend fun timer(ticket: AlarmTicket): ShadowAlarmManager.ScheduledAlarm = withTimeout(3_000) {
        while (timers.none { it.triggerAtMs == ticket.due }) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(5)
        }
        timers.single { it.triggerAtMs == ticket.due }
    }

    @Test fun installOverRearmsTheSameTicketEvenIfAndroidDeclinesItsBackupJob() = alarmProcessFixture {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val ticket = setAlarm()
        loseOsRegistrations(ticket)
        Shadow.extract<ShadowJobScheduler>(jobs).failOnJob(ticket.jobId)
        replacePackage()
        assertEquals(AlarmManager.RTC_WAKEUP, timer(ticket).type)
        assertNull(jobs.getPendingJob(ticket.jobId))
        assertEquals(ticket, store.read(ticket.session)?.pending)
        assertTrue(db.load(ticket.session).messages.isEmpty())
        assertTrue(store.cancel(ticket))
        replacePackage()
        assertEquals(AlarmPhase.Cancelled, store.read(ticket.session)?.phase)
        assertTrue(timers.isEmpty())
    }

    @Test fun installOverCatchesATicketThatBecameDueWithNoRetainedOsSignals() = alarmProcessFixture {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val pending = setAlarm()
        loseOsRegistrations(pending)
        val due = pending.makeDue(db, 100)
        store.trace(due) { it.copy(timerAt = due.due) }
        replacePackage()
        val trigger = timer(due)
        val scheduled = checkNotNull(jobs.getPendingJob(due.jobId))
        assertEquals(due.id, scheduled.extras.getString(AndroidAlarmScheduler.ID))
        assertEquals("rivet-alarm:${due.id}", shadowOf(trigger.operation).savedIntent.dataString)
        assertFalse(runAlarm(app, "stale-token", due.jobId) { error("Unexpected wake") })
        val wake = due.event(System.currentTimeMillis())
        db.save(listOf(wake), true, due.session, alarm = due)
        store.trace(due) { it.copy(responseAt = System.currentTimeMillis()) }
        db.completeAlarmTurn(listOf(wake, AgentMessage.assistant("Saved")), due, wake)
        manager.cancel(checkNotNull(trigger.operation))
        jobs.cancel(due.jobId)
        replacePackage()
        assertFalse(runAlarm(app, due.id, due.jobId) { error("Completed wake replayed") })
        assertEquals(AlarmPhase.Completed, store.read(due.session)?.phase)
        assertEquals(listOf(wake, AgentMessage.assistant("Saved")), db.load(due.session).messages)
        assertTrue(timers.isEmpty())
    }

    @Test fun firstChatLaunchAlsoRearmsAMissedPendingWakeWithoutAnUpdateCallback() = alarmProcessFixture {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val pending = setAlarm()
        loseOsRegistrations(pending)
        val due = pending.makeDue(db, 100)
        val registry = SessionRunRegistry.forApplication(app)
        val vm = ChatViewModel(app, registry.sessions, ProviderRuntimeSource { error("No provider on launch") },
            { _, _ -> error("No provider on launch") }, runRegistry = registry)
        try {
            withTimeout(10_000) { vm.uiState.first { it.ready && it.currentSessionId == due.session } }
            assertEquals(AlarmManager.RTC_WAKEUP, timer(due).type)
            assertEquals(due, store.read(due.session)?.pending)
            assertTrue(db.load(due.session).messages.isEmpty())
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun grantSchedulesAClockAlarmWithPrivateWakeAndRivetShowIntent() = alarmProcessFixture {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val ticket = setAlarm()
        assertNull(manager.nextAlarmClock)
        assertEquals(AlarmSignal.Inexact, store.read(ticket.session)?.receipt?.signal)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ModelAlarmReceiver().onReceive(app, Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED))
        withTimeout(3_000) { while (store.read(ticket.session)?.receipt?.signal != AlarmSignal.Exact) delay(5) }
        val clock = checkNotNull(manager.nextAlarmClock)
        assertEquals(ticket.due, clock.triggerTime)
        val show = shadowOf(clock.showIntent)
        assertTrue(show.isImmutable)
        assertEquals("com.kaiser.rivet.MainActivity", show.savedIntent.component?.className)
        val wake = shadowOf(timers.single().operation)
        assertTrue(wake.isImmutable)
        assertNull(wake.savedIntent.extras)
        assertEquals("com.kaiser.rivet.EXACT_MODEL_ALARM", wake.savedIntent.action)
    }

    @Test fun deniedForegroundStartPromotesTheSamePendingJobInsteadOfLosingIt() = alarmProcessFixture {
        val ticket = setAlarm().makeDue(db, 100)
        val denied = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? =
                throw IllegalStateException("Fixture denies foreground execution")
        }
        ModelAlarmReceiver().onReceive(denied,
            Intent("com.kaiser.rivet.EXACT_MODEL_ALARM", Uri.parse("rivet-alarm:${ticket.id}")))
        withTimeout(3_000) { while (jobs.getPendingJob(ticket.jobId)?.isExpedited != true) delay(5) }
        assertEquals(ticket.id, checkNotNull(jobs.getPendingJob(ticket.jobId)).extras.getString(AndroidAlarmScheduler.ID))
        assertEquals(ticket, store.read(ticket.session)?.pending)
        assertTrue(db.load(ticket.session).messages.isEmpty())
    }

    @Test fun exactTimerHandsOffToPrivateForegroundServiceWithoutRunningTheProviderInReceiver() = alarmProcessFixture {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val ticket = setAlarm().makeDue(db, 100)
        val receiver = ModelAlarmReceiver()
        receiver.onReceive(app, Intent("com.kaiser.rivet.EXACT_MODEL_ALARM", Uri.parse("rivet-alarm:${ticket.id}")))
        val service = checkNotNull(shadowOf(app).nextStartedService)
        val component = checkNotNull(service.component)
        assertEquals("com.kaiser.rivet.alarm.AlarmWakeService", component.className)
        assertEquals(ticket.id, service.getStringExtra(AndroidAlarmScheduler.ID))
        assertFalse(service.extras.toString().contains("private fixture note"))
        assertEquals(ticket, store.read(ticket.session)?.pending)
        assertNotNull(jobs.getPendingJob(ticket.jobId))
        assertTrue(db.load(ticket.session).messages.isEmpty())
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val runnerType = Class.forName(component.className).asSubclass(Service::class.java)
        val controller = Robolectric.buildService(runnerType, service).create()
        try {
            val runner = controller.get()
            assertEquals(Service.START_NOT_STICKY, runner.onStartCommand(service, 0, 1))
            val state = shadowOf(runner)
            val notice = checkNotNull(state.lastForegroundNotification)
            assertEquals("ai-alarm-progress", notice.channelId)
            assertEquals("Rivet is running an alarm", notice.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
            withTimeout(3_000) { while (!state.isForegroundStopped) delay(5) }
            assertEquals(ticket, store.read(ticket.session)?.pending)
            assertTrue(store.read(ticket.session)?.receipt?.offline == true)
            assertNotNull(jobs.getPendingJob(ticket.jobId))
        } finally {
            controller.destroy()
        }
    }
}

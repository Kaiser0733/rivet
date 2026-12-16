package com.kaiser.rivet.alarm

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.pm.PackageManager
import android.os.Bundle
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.chat.SessionRunRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class AlarmTrialTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Suppress("DEPRECATION")
    private fun trialBuild(enabled: Boolean) {
        val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
        pkg.applicationInfo!!.metaData = Bundle().apply { putBoolean("com.kaiser.rivet.ALARM_TRIAL", enabled) }
        shadowOf(app.packageManager).installPackage(pkg)
        assertEquals(enabled, AlarmTrial.available(app))
    }

    private fun fixture(block: suspend SessionRunRegistry.() -> Unit) = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val registry = SessionRunRegistry(app)
        try {
            withTimeout(15_000) { registry.block() }
        } finally {
            registry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    @Test fun privateCheckUsesAHiddenChatOfflineAndCreditsOnlyAReplyBeforeReturn() = fixture {
        val registry = this
        val real = checkNotNull(sessions.create(null).id)
        val message = AgentMessage.user("Private chat")
        sessions.save(listOf(message), false, real)
        val alarms = AlarmStore(app, sessions)
        trialBuild(true)
        suspend fun checkWake(reopened: Boolean): String {
            assertNull(AlarmTrial.start(app, sessions, alarms))
            assertNotNull(AlarmTrial.start(app, sessions, alarms))
            val ticket = checkNotNull(alarms.trial()?.pending)
            assertTrue(ticket.probe)
            assertFalse(ticket.session in sessions.list().map { it.id })
            assertTrue(runCatching { sessions.select(ticket.session) }.isFailure)
            val job = app.getSystemService(JobScheduler::class.java).getPendingJob(ticket.jobId)
            assertEquals(JobInfo.NETWORK_TYPE_NONE, checkNotNull(job).networkType)
            AlarmTrial.visible(app, false)
            val due = ticket.makeDue(sessions, late = 0L)
            if (reopened) AlarmTrial.visible(app, true)
            repeat(2) {
                assertFalse(runAlarm(app, due.id, due.jobId, registry, network = { error("No network needed") }))
            }
            val receipt = checkNotNull(alarms.trial())
            assertEquals(receipt.result, AlarmPhase.Completed, receipt.phase)
            val messages = sessions.load(ticket.session).messages
            assertEquals(1, messages.count { it.internalContext?.kind == ALARM_CONTEXT })
            assertEquals(1, messages.count { it.text == AlarmTrial.REPLY })
            assertFalse(messages.any { it.isHumanUserTurn })
            assertEquals(real, sessions.load().id)
            assertEquals(listOf(message), sessions.load().messages)
            return receipt.result
        }
        assertTrue(checkWake(false).startsWith("PASS"))
        assertTrue(checkWake(true).startsWith("Inconclusive"))
    }

    @Test fun build45HasADeadlineHintAndNoNetworkRequirementForThePhoneCheck() = fixture {
        if (!AlarmTrial.available(app)) trialBuild(true)
        val store = AlarmStore(app, sessions)
        assertNull(AlarmTrial.start(app, sessions, store))
        val ticket = checkNotNull(store.trial()?.pending)
        val job = checkNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(ticket.jobId))
        assertEquals(JobInfo.NETWORK_TYPE_NONE, job.networkType)
        assertTrue("A local probe shouldn't wait for ordinary job batching", job.maxExecutionDelayMillis in
            job.minLatencyMillis..job.minLatencyMillis + 30_000L)
        assertTrue(store.cancel(ticket))
        assertFalse(runAlarm(app, ticket.id, ticket.jobId, this) { error("Canceled check ran") })
        assertEquals(AlarmPhase.Cancelled, store.trial()?.phase)
    }

    @Test fun atHomeWhenTheCheckCompletesPostsOnePrivateReceipt() = fixture {
        val store = AlarmStore(app, sessions)
        trialBuild(true)
        assertNull(AlarmTrial.start(app, sessions, store))
        AlarmTrial.visible(app, false)
        val ticket = checkNotNull(store.trial()?.pending).makeDue(sessions, late = 0L)
        repeat(2) {
            assertFalse(runAlarm(app, ticket.id, ticket.jobId, this, network = { error("Offline only") }))
        }
        AlarmTrial.visible(app, true)
        val row = checkNotNull(store.trial())
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val note = manager.activeNotifications.singleOrNull { it.notification.channelId == "ai-alarms" }
        assertNotNull("No alarm notification while Rivet was out of view", note)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, note!!.notification.visibility)
        assertTrue("Result must name what passed: ${row.result}", row.result.startsWith("PASS · offscreen"))
        assertFalse(row.result.contains("Recents"))
    }

    @Test fun localReplyWithNotificationsOffExplainsTheMissingAlert() = fixture {
        val store = AlarmStore(app, sessions)
        trialBuild(true)
        shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        assertNull(AlarmTrial.start(app, sessions, store))
        AlarmTrial.visible(app, false)
        val ticket = checkNotNull(store.trial()?.pending).makeDue(sessions, late = 0L)
        assertFalse(runAlarm(app, ticket.id, ticket.jobId, this, network = { error("Offline only") }))
        val row = checkNotNull(store.trial())
        assertEquals(AlarmPhase.Completed, row.phase)
        assertTrue(row.result, "notifications off" in row.result)
        assertTrue(app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test fun returningBeforeDeliveryIsNotBackgroundEvidence() = fixture {
        val store = AlarmStore(app, sessions)
        trialBuild(true)
        for (home in listOf(false, true)) {
            assertNull(AlarmTrial.start(app, sessions, store))
            if (home) {
                AlarmTrial.visible(app, false)
                AlarmTrial.visible(app, true)
            }
            val ticket = checkNotNull(store.trial()?.pending).makeDue(sessions, late = 0L)
            assertFalse(runAlarm(app, ticket.id, ticket.jobId, this, network = { error("Offline only") }))
            val row = checkNotNull(store.trial())
            assertTrue(row.result, row.result.startsWith("Inconclusive"))
            assertTrue(row.result, (if (home) "reopened" else "foreground") in row.result)
            assertTrue(row.result, "late" in row.result)
        }
    }

    @Test fun regularBuildNeitherArmsNorContinuesPrivateCheckAndFailureLeavesNoChat() = fixture {
        val alarms = AlarmStore(app, sessions)
        trialBuild(false)
        assertNotNull(AlarmTrial.start(app, sessions, alarms))
        assertNull(alarms.trial())
        trialBuild(true)
        val denied = AlarmStore(sessions, object : AlarmScheduler {
            override fun schedule(ticket: AlarmTicket, replace: Boolean) = false
            override fun cancel(ticket: AlarmTicket, includeJob: Boolean) = Unit
        })
        assertNotNull(AlarmTrial.start(app, sessions, denied))
        assertNull(alarms.trial())
        sessions.readAlarmDatabase { db ->
            assertFalse(db.rawQuery("SELECT id FROM sessions WHERE provider_id='rivet-alarm-check'",
                null).use { it.moveToFirst() })
        }
        assertNull(AlarmTrial.start(app, sessions, alarms))
        val pending = checkNotNull(alarms.trial()?.pending)
        trialBuild(false)
        assertFalse(runAlarm(app, pending.id, pending.jobId, this, network = { error("No network") }) {
            error("Regular builds cannot run the stub")
        })
        assertEquals(AlarmPhase.Blocked, alarms.trial()?.phase)
    }
}

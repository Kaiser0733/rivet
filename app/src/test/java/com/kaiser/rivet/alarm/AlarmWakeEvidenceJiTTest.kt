package com.kaiser.rivet.alarm

import android.app.job.JobScheduler
import android.content.Intent
import android.net.Uri
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.ApprovalDecision
import com.kaiser.rivet.agent.ApprovalPolicy
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.runtime.TermuxBridge
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobScheduler

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmWakeEvidenceJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db by lazy { CodingSessions(app) }
    private val store by lazy { AlarmStore(app, db) }
    private val jobs get() = app.getSystemService(JobScheduler::class.java).allPendingJobs

    @Test fun anAlarmCannotUseYoloToBypassReviewForTheExternalTerminal() {
        val bridge = TermuxBridge(app)
        val call = AgentToolCall("term", "termux_command", """{"command":"pwd"}""")
        val wake = bridge.prepare(call, null, fromAlarm = true) { error("No grant") }
        val direct = bridge.prepare(call, null) { error("No grant") }
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Yolo, wake))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, direct))
    }

    private suspend fun pending(): AlarmTicket {
        val session = checkNotNull(db.create(null).id)
        val route = ComposerRoutePin("private-account", "private-model", "private-revision")
        db.setModelSelection(session, SessionModelSelection(route.providerId, route.modelId))
        val permit = AlarmPermit(session, route, null, db.userPrompt(session).revision(), AutonomyMode.Ask)
        check(store.enable(permit))
        val zone = ZoneId.of("Asia/Kolkata")
        val due = checkNotNull(AlarmTime.parse("11:15", System.currentTimeMillis() + 60_000, zone))
        return AlarmTicket(permit, due, zone.id, "private-note", "private-access", null, null).also {
            assertNull(store.arm(it))
        }
    }

    private suspend fun list(owner: AlarmPermit): String {
        val tool = AlarmTool(owner, "private-access", null, null, store, emptyList()) { true }
        return tool.prepare(AgentToolCall("list", "list_alarms", "{}")).execute().content
    }

    @Test fun dueRealTimerRequestsTheSameJobNowWithoutRunningANetworkTurnInTheReceiver() = alarmProcessFixture {
        val ticket = pending().makeDue(db, 1_000)
        fun receive() = ModelAlarmReceiver().onReceive(app, Intent(AndroidAlarmScheduler.WAKE,
            Uri.parse("rivet-alarm:${ticket.id}")))
        receive()
        withTimeout(5_000) { while (!jobs.single().isExpedited) delay(10) }
        receive()
        assertEquals(ticket.jobId, jobs.single().id)
        assertTrue(jobs.single().isPersisted)
        assertEquals(ticket, store.read(ticket.session)?.pending)
        assertTrue(db.load(ticket.session).messages.isEmpty())
        withTimeout(5_000) { while ("timer+" !in list(ticket.permit)) delay(10) }
    }

    @Test fun reconciledAlarmReportsTheGrantItActuallyUsedNotItsInitialFallback() = alarmProcessFixture {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val ticket = pending()
        assertEquals(AlarmSignal.Inexact, store.read(ticket.session)?.receipt?.signal)
        assertTrue(list(ticket.permit), "armed=Inexact" in list(ticket.permit))
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        store.reconcile()
        assertEquals(ticket, store.read(ticket.session)?.pending)
        assertEquals(ticket.jobId, jobs.single().id)
        assertEquals(AlarmSignal.Exact, store.read(ticket.session)?.receipt?.signal)
        assertTrue(list(ticket.permit), "armed=Exact" in list(ticket.permit))
        ticket.makeDue(db)
        store.reconcile()
        assertEquals("Delivering must not overwrite the arm mode.", AlarmSignal.Exact,
            store.read(ticket.session)?.receipt?.signal)
    }

    @Test fun expeditedQuotaFailureLeavesTheOriginalJobAndOfflineWakeUnclaimed() = alarmProcessFixture {
        val ticket = pending().makeDue(db, 1_000)
        val scheduler = Shadow.extract<ShadowJobScheduler>(app.getSystemService(JobScheduler::class.java))
        scheduler.failExpeditedJob(true)
        ModelAlarmReceiver().onReceive(app, Intent(AndroidAlarmScheduler.WAKE, Uri.parse("rivet-alarm:${ticket.id}")))
        withTimeout(5_000) { while ("timer+" !in list(ticket.permit)) delay(10) }
        assertFalse(jobs.single().isExpedited)
        assertEquals(ticket.jobId, jobs.single().id)
        assertTrue(runAlarm(app, ticket.id, ticket.jobId, network = { false }) { error("No provider offline") })
        assertEquals(ticket, store.read(ticket.session)?.pending)
        val line = list(ticket.permit)
        assertTrue(line, "offline" in line && "job+" in line && "claim+" !in line && "provider+" !in line)
    }

    @Test fun claimedObservationWithoutAnyNewAnswerCannotCountAsDelivered() = runBlocking<Unit> {
        val ticket = pending().makeDue(db)
        val old = AgentMessage.assistant("Unrelated answer")
        db.save(listOf(old, ticket.event(System.currentTimeMillis())), true, ticket.session, alarm = ticket)
        assertTrue(store.finish(ticket, AlarmPhase.Completed, "Done"))
        assertEquals(AlarmPhase.Unknown, store.read(ticket.session)?.phase)
        assertTrue(store.pending().isEmpty())
        val line = list(ticket.permit)
        assertTrue(line, "Unknown" in line && "claim+" in line && "reply+" !in line)
        assertFalse("private-" in line)
    }

    @Test fun foregroundAnswerCannotCompleteAnOlderAlarmEvenWithProviderEvidence() = runBlocking<Unit> {
        val ticket = pending().makeDue(db)
        val wake = ticket.event(System.currentTimeMillis())
        db.save(listOf(wake), true, ticket.session, alarm = ticket)
        store.trace(ticket) { it.copy(responseAt = System.currentTimeMillis()) }
        val unrelated = listOf(wake, AgentMessage.user("Another turn"), AgentMessage.assistant("Done"))
        db.completeAlarmTurn(unrelated, ticket, wake)
        assertTrue(store.finish(ticket, AlarmPhase.Unknown, "No saved reply confirmed."))
        val row = checkNotNull(store.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, row.phase)
        assertNull(row.receipt.replyAt)
        assertNull(row.receipt.replyEventId)
        assertEquals(unrelated, db.load(ticket.session).messages)
    }

    @Test fun twoIdenticalWakeObservationsAreStillDifferentEvents() = runBlocking<Unit> {
        val ticket = pending().makeDue(db)
        val wake = ticket.event(System.currentTimeMillis())
        db.save(listOf(wake), true, ticket.session, alarm = ticket)
        store.trace(ticket) { it.copy(responseAt = System.currentTimeMillis()) }
        val duplicate = wake.copy()
        db.completeAlarmTurn(listOf(wake, duplicate, AgentMessage.assistant("Done")), ticket, duplicate)
        assertTrue(store.finish(ticket, AlarmPhase.Unknown, "No saved reply confirmed."))
        assertNull(store.read(ticket.session)?.receipt?.replyEventId)
    }

    @Test fun olderClaimWithoutAnEventIdCannotPretendTheLastReplyIsItsOwn() = runBlocking<Unit> {
        val ticket = pending().makeDue(db)
        val wake = ticket.event(System.currentTimeMillis())
        db.save(listOf(wake), true, ticket.session, alarm = ticket)
        store.trace(ticket) { it.copy(responseAt = System.currentTimeMillis(), claimEventId = null) }
        db.completeAlarmTurn(listOf(wake, AgentMessage.assistant("Possibly correct")), ticket, wake)
        assertTrue(store.finish(ticket, AlarmPhase.Unknown, "No saved reply confirmed."))
        val row = checkNotNull(store.read(ticket.session))
        assertEquals(AlarmPhase.Unknown, row.phase)
        assertNull(row.receipt.replyAt)
        assertNull(row.receipt.replyEventId)
    }

    @Test fun blockedIsNotVanishedAndCannotBeReadOnAnotherRoute() = runBlocking<Unit> {
        val ticket = pending().makeDue(db)
        assertTrue(store.finish(ticket, AlarmPhase.Blocked, "Project unavailable. No request sent.", pendingOnly = true))
        val line = list(ticket.permit)
        assertTrue(line, "Blocked" in line && "Project unavailable" in line && "provider+" !in line)
        assertFalse("private-" in line)
        assertFalse("Project unavailable" in list(ticket.permit.copy(route = ticket.permit.route.copy(modelId = "different"))))
    }
}

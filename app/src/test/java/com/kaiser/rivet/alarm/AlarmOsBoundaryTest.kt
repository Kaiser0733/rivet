package com.kaiser.rivet.alarm

import android.app.AlarmManager
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Intent
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AlarmOsBoundaryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    private class Fixture : ProviderClient {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible,
            "API", "https://example.invalid/v1", "low-cost-fixture")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture-only") }
        val calls = AtomicInteger()
        override suspend fun listModels() = emptyList<ModelInfo>()
        override suspend fun testConnection() = TestResult(false, "offline fixture")

        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            assertEquals(config.model, request.model)
            return when (calls.incrementAndGet()) {
                1 -> {
                    assertTrue(request.tools.any { it.name == "set_alarm" })
                    AgentResponse(toolCalls = listOf(AgentToolCall("schedule", "set_alarm",
                        """{"time":"10hr","message":"Read notebook Q7"}""")))
                }
                2 -> {
                    assertTrue(request.messages.flatMap { it.toolResults }.any { !it.error && it.callId == "schedule" })
                    AgentResponse("Waiting")
                }
                3 -> {
                    val note = request.messages.single { it.provenance == MessageProvenance.Observation &&
                        "Read notebook Q7" in it.text }
                    assertTrue("late" in note.text)
                    assertFalse(request.tools.any { it.name in setOf("set_alarm", "termux_command", "spawn_process") })
                    AgentResponse("Reply from background")
                }
                else -> error("unexpected extra request")
            }
        }
    }

    private suspend fun arm(client: Fixture): AlarmTicket {
        val registry = SessionRunRegistry(app)
        val sessions = registry.sessions
        val id = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(id)
        val vm = ChatViewModel(app, sessions, client.source, { _, _ -> client }, runRegistry = registry)
        try {
            withTimeout(10_000) {
                vm.uiState.first { it.currentSessionId == id && it.ready && !it.projectLoading }
                assertTrue(vm.enableModelAlarm(id))
                assertTrue(vm.send("Schedule the notebook check."))
                val approval = vm.uiState.first { it.pendingApproval != null || it.error != null }
                val card = requireNotNull(approval.pendingApproval) { approval.error ?: "No review" }
                assertEquals(id, card.sessionId)
                assertEquals("set_alarm", card.call.name)
                vm.approve(card.approvalToken)
                vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Waiting" }
                while (registry.hasActiveRuns()) delay(5)
            }
            assertEquals(2, client.calls.get())
            return checkNotNull(vm.modelAlarms?.read(id)?.pending)
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            registry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun aLostJobAndRtcSignalRecoverButDoNotWakeEarlyOrTwice() = runBlocking<Unit> {
        val client = Fixture()
        val ticket = arm(client)
        val jobs = app.getSystemService(JobScheduler::class.java)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        @Suppress("DEPRECATION")
        fun verifySignals() {
            val job = checkNotNull(jobs.getPendingJob(ticket.jobId))
            assertTrue(job.isPersisted)
            assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
            assertEquals(ModelAlarmJob::class.java.name, job.service.className)
            assertEquals(setOf(AndroidAlarmScheduler.ID), job.extras.keySet())
            assertEquals(ticket.id, job.extras.getString(AndroidAlarmScheduler.ID))
            val signal = alarms.scheduledAlarms.single { it.triggerAtMs == ticket.due }
            assertEquals(AlarmManager.RTC_WAKEUP, signal.type)
            assertTrue(signal.isAllowWhileIdle)
            val sender = shadowOf(signal.operation)
            assertTrue(sender.isImmutable)
            val intent = sender.savedIntent
            assertEquals(ModelAlarmReceiver::class.java.name, intent.component?.className)
            assertNull(intent.extras)
            assertFalse("Read notebook" in intent.dataString.orEmpty())
        }
        verifySignals()
        AndroidAlarmScheduler(app).cancel(ticket)
        assertNull(jobs.getPendingJob(ticket.jobId))
        val cold = SessionRunRegistry.forApplication(app)
        val runners = AtomicInteger()
        suspend fun wake(online: Boolean): Boolean = runAlarm(app, ticket.id, ticket.jobId, cold, { online }) {
            runners.incrementAndGet()
            ChatViewModel(app, cold.sessions, client.source, { _, _ -> client }, runRegistry = cold, alarmRunner = true)
        }
        try {
            ModelAlarmReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
            withTimeout(8_000) {
                while (jobs.getPendingJob(ticket.jobId) == null ||
                    alarms.scheduledAlarms.none { it.triggerAtMs == ticket.due }) delay(5)
            }
            verifySignals()
            assertTrue(wake(true))
            ticket.makeDue(cold.sessions, late = 3_600_000L)
            assertTrue(wake(false))
            assertEquals(0, runners.get())
            assertFalse(wake(true))
            assertFalse(wake(true))
            assertEquals(1, runners.get())
            assertEquals(3, client.calls.get())
            val reopened = CodingSessions(app)
            val rows = reopened.load(ticket.session).messages
            assertEquals(1, rows.count { it.internalContext?.kind == ALARM_CONTEXT })
            assertEquals(1, rows.count { it.text == "Reply from background" })
            assertEquals(AlarmPhase.Completed, AlarmStore(app, reopened).read(ticket.session)?.phase)
        } finally {
            cold.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun afterChoosingAnotherModelAndBackNoOldSignalMayDispatch() = runBlocking<Unit> {
        val client = Fixture()
        val ticket = arm(client)
        val cold = SessionRunRegistry(app)
        try {
            val id = ticket.session
            val old = checkNotNull(cold.sessions.modelSelection(id))
            ticket.makeDue(cold.sessions)
            cold.sessions.setModelSelection(id, SessionModelSelection(old.providerId, "new-model"))
            cold.sessions.setModelSelection(id, old)
            assertNull(AlarmStore(app, cold.sessions).read(id)?.pending)
            assertFalse(runAlarm(app, ticket.id, ticket.jobId, cold, { true }) { error("Stale alarm dispatched") })
            assertEquals(2, client.calls.get())
            assertEquals("Waiting", cold.sessions.load(id).messages.last().text)
        } finally {
            cold.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}

package com.kaiser.rivet.chat

import android.app.AlarmManager
import android.app.job.JobScheduler
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmChatJiTTest {
    @Test fun pinnedChatArmsWithoutUi() = ask(pinned = true)
    @Test fun defaultChatArmsWithoutUi() = ask(pinned = false)
    @Test fun ordinaryTurnDoesNotPinTheDefaultModelOrCreateAJob() = ask(pinned = false, schedule = false)

    private fun ask(pinned: Boolean, schedule: Boolean = true) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val jobs = app.getSystemService(JobScheduler::class.java)
        val timers = app.getSystemService(AlarmManager::class.java)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.rename(id, "Notebook")
        val config = ProviderConfig("cloud", ProviderType.OpenAiCompatible, "Cloud", "https://example.invalid", "fixture")
        if (pinned) store.setModelSelection(id, SessionModelSelection(config.id, config.model))
        val requests = mutableListOf<AgentRequest>()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                if (!schedule || requests.size != 1 || request.tools.none { it.name == "set_alarm" }) return AgentResponse("Done")
                return AgentResponse(toolCalls = listOf(AgentToolCall("wait", "set_alarm",
                    """{"time":"10hr","message":"Check the notebook"}""")))
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") }
        val vm = ChatViewModel(app, store, source, { _, _ -> client })
        try {
            withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
            val beforeSend = System.currentTimeMillis()
            assertTrue(vm.send("Check the notebook again after ten hours."))
            val state = withTimeout(15_000) {
                vm.uiState.first { it.pendingApproval != null || it.error != null || it.messages.any { row -> row.text == "Done" } }
            }
            assertEquals(null, state.error)
            assertTrue(requests.first().tools.map { it.name }.containsAll(listOf("set_alarm", "cancel_alarm", "list_alarms")))
            assertNull(state.pendingApproval)
            if (!schedule) {
                assertTrue(jobs.allPendingJobs.isEmpty())
                assertNull(timers.nextAlarmClock)
                assertNull(store.modelSelection(id))
                return@runBlocking
            }
            assertEquals(SessionModelSelection(config.id, config.model), store.modelSelection(id))
            assertEquals(2, requests.size)
            val outcome = store.load(id).messages.flatMap { it.toolResults }.single()
            assertFalse(outcome.content, outcome.error)
            val pending = jobs.allPendingJobs.single()
            assertTrue(pending.isPersisted)
            val afterReply = System.currentTimeMillis()
            val exactTrigger = checkNotNull(timers.nextAlarmClock).triggerTime
            assertTrue(exactTrigger in (beforeSend + TEN_HOURS)..(afterReply + TEN_HOURS))
            // The exact timer leads; the backup job must not claim the wake first.
            val backupTarget = exactTrigger + 15_000L
            assertTrue(pending.minLatencyMillis in (backupTarget - afterReply)..(backupTarget - beforeSend))
            assertEquals(setOf("alarm"), pending.extras.keySet())
            assertFalse(pending.extras.toString().contains("notebook"))
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    private companion object {
        const val TEN_HOURS = 36_000_000L
    }
}

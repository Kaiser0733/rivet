package com.kaiser.rivet.chat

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
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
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

// The same source runs on C. Without the new switch we still send through the real coordinator
// and inspect the request and Android job, rather than treating a missing class as a failure.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmChatJiTTest {
    @Test fun noAlarmToolInOrdinaryChat() = ask(enable = false, approve = false)
    @Test fun optInExposesToolAndApprovalCanArmOneAndroidJob() = ask(enable = true, approve = true)
    @Test fun optInLetsAskRejectBeforeAnyAlarmIsArmed() = ask(enable = true, approve = false)

    private suspend fun enableIfPresent(vm: ChatViewModel, id: String) {
        val method = vm.javaClass.methods.singleOrNull {
            it.name.substringBefore('$') == "enableModelAlarm" && it.parameterCount == 2
        } ?: return
        val enabled = suspendCoroutineUninterceptedOrReturn<Boolean> { method.invoke(vm, id, it) }
        check(enabled)
    }

    private fun ask(enable: Boolean, approve: Boolean) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val jobs = app.getSystemService(JobScheduler::class.java)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.rename(id, "Notebook")
        val config = ProviderConfig("cloud", ProviderType.OpenAiCompatible, "Cloud", "https://example.invalid", "fixture")
        store.setModelSelection(id, SessionModelSelection(config.id, config.model))
        val requests = mutableListOf<AgentRequest>()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                if (requests.size != 1 || request.tools.none { it.name == "set_alarm" }) return AgentResponse("Done")
                return AgentResponse(toolCalls = listOf(AgentToolCall("wait", "set_alarm",
                    """{"time":"10hr","message":"Check the notebook"}""")))
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "test") }
        val vm = ChatViewModel(app, store, source, { _, _ -> client })
        try {
            withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
            if (enable) enableIfPresent(vm, id)
            assertTrue(vm.send("Check the notebook again after ten hours."))
            val state = withTimeout(15_000) {
                vm.uiState.first { it.pendingApproval != null || it.error != null || it.messages.any { row -> row.text == "Done" } }
            }
            assertEquals(null, state.error)
            assertEquals("model receives set_alarm only after opt-in", enable,
                requests.first().tools.any { it.name == "set_alarm" })
            assertTrue(jobs.allPendingJobs.isEmpty())
            if (!enable) {
                assertNull(state.pendingApproval)
                assertEquals(1, requests.size)
                return@runBlocking
            }
            val review = checkNotNull(state.pendingApproval)
            assertEquals(id, review.sessionId)
            assertTrue(review.detail.contains("Check the notebook"))
            assertTrue(review.detail.contains("late"))
            if (approve) vm.approve(review.approvalToken) else vm.deny(review.approvalToken)
            val done = withTimeout(15_000) { vm.uiState.first { !it.streaming && it.pendingApproval == null } }
            assertEquals(null, done.error)
            assertEquals(2, requests.size)
            val outcome = store.load(id).messages.flatMap { it.toolResults }.single()
            assertEquals(outcome.content, !approve, outcome.error)
            val pending = jobs.allPendingJobs
            assertEquals(if (approve) 1 else 0, pending.size)
            if (approve) {
                assertTrue(pending.single().isPersisted)
                assertTrue(pending.single().minLatencyMillis in 35_900_000L..36_000_000L)
                assertEquals(setOf("alarm"), pending.single().extras.keySet())
                assertFalse(pending.single().extras.toString().contains("notebook"))
            }
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

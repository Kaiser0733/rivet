package com.kaiser.rivet.alarm

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmExactPermissionJiTTest {
    @Test fun missingExactAccessIsSurfacedAtAlarmSetTimeAndClearsOnGrant() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val calls = AtomicInteger()
        val client = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "Fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse =
                if (calls.incrementAndGet() == 1) AgentResponse(toolCalls = listOf(AgentToolCall("wake", AlarmTool.NAME,
                    """{"time":"10hr","message":"Check the notebook"}""")))
                else AgentResponse("Waiting for my alarm.")
        }
        val id = checkNotNull(sessions.create(null).id)
        sessions.setModelSelection(id, SessionModelSelection(config.id, config.model))
        val chat = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") },
            { _, _ -> client })
        try {
            withTimeout(10_000) {
                chat.uiState.first { it.ready && it.currentSessionId == id && !it.projectLoading }
            }
            assertTrue(chat.send("Check the notebook in ten hours."))
            withTimeout(10_000) {
                chat.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Waiting for my alarm." }
            }
            val slot = checkNotNull(AlarmStore(app, sessions).read(id))
            assertEquals("without exact access the timer is approximate", AlarmSignal.Inexact, slot.receipt.signal)
            assertEquals("the user must be told at set time", true, alarmExactPrompt(chat.uiState.value))

            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            chat.resumeSession(id)
            withTimeout(10_000) { chat.uiState.first { !alarmExactPrompt(it) } }
            assertEquals("granting exact access re-arms the alarm exactly",
                AlarmSignal.Exact, AlarmStore(app, sessions).read(id)?.receipt?.signal)
        } finally {
            chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }

    private fun alarmExactPrompt(state: com.kaiser.rivet.chat.ChatUiState): Boolean =
        state.javaClass.getDeclaredField("alarmExactPrompt").apply { isAccessible = true }.getBoolean(state)
}

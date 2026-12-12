package com.kaiser.rivet.chat

import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SelectedSkillJiTTest {
    private var chat: ChatViewModel? = null
    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun close() = runBlocking {
        chat?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        chat?.runRegistry?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
        Dispatchers.resetMain()
    }

    @Test fun reviewUsesOneGuideInTheNormalRequest() =
        selected("review-diff", "A useful finding names a changed line")

    @Test fun diagnoseUsesOneGuideInTheNormalRequest() =
        selected("diagnose-test-failure", "A failed test is a clue")

    @Test fun theManualGestureStillWorks() =
        selected("rivet-manual", "Settings → Autonomy")

    private fun selected(name: String, line: String) {
        val request = send("/$name Check this change.").single()
        assertFalse(request.system.contains(line))
        val evidence = request.messages.filter { it.provenance == MessageProvenance.Evidence }
        assertEquals("One selected body, without a picker round trip", 1,
            evidence.joinToString { it.text }.split(line).size - 1)
    }

    @Test fun greetingDoesNotCarryASkillCatalogue() {
        val request = send("Hello").single()
        assertFalse("No ambient catalogue on ordinary chat", request.messages.any { "<available_skills>" in it.text })
    }

    @Test fun anUnknownNameDoesNotListUnrelatedSkills() {
        val reply = send("Test the missing name.", "missing").last().messages.flatMap { it.toolResults }.single()
        assertTrue(reply.error)
        assertTrue(reply.content.contains("skill_not_found"))
        assertFalse("An unknown skill is not a catalogue request", reply.content.contains("rivet-manual"))
    }

    @Test fun theModelCannotLoadAManualGuideOnItsOwn() {
        val reply = send("Check this change.", "review-diff").last().messages.flatMap { it.toolResults }.single()
        assertTrue(reply.error)
        assertFalse(reply.content.contains("A useful finding"))
    }

    private fun send(prompt: String, tool: String? = null) = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(null).id)
        sessions.clearAutoTitle(id)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model", manualContextWindowTokens = 64_000)
        val requests = mutableListOf<AgentRequest>()
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                if (tool != null && requests.size == 1) {
                    return AgentResponse(toolCalls = listOf(AgentToolCall("read", "skill", """{"name":"$tool"}""")))
                }
                return AgentResponse(text = "Fixture complete.")
            }
        }
        val vm = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") }, { _, _ -> provider })
        chat = vm
        withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id } }
        assertTrue(vm.send(prompt))
        val done = withTimeout(10_000) {
            vm.uiState.first { !it.streaming && (it.error != null || it.messages.any { m -> m.text == "Fixture complete." }) }
        }
        assertNull(done.error)
        assertEquals(if (tool == null) 1 else 2, requests.size)
        requests
    }
}

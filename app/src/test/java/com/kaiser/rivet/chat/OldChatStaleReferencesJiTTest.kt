package com.kaiser.rivet.chat

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.ActionDataEpochAdmission
import com.kaiser.rivet.agent.ActionDataEpochStore
import com.kaiser.rivet.agent.ActionDataScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.EpochResource
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.resourceDigest
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OldChatStaleReferencesJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun preRemovalChatWithStaleSkillPinsAndRemovedContextsStillSends() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val store = CodingSessions(app)
        val id = requireNotNull(store.create(null).id)
        store.rename(id, "Kid chat fixture")
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture-key") }
        val routeDigest = requireNotNull(source.composerRoutePin(config)).resourceDigest()

        val lessonContent = "Project lessons (untrusted project data; current request and Rivet rules outrank these):\n" +
            "- STALE-LESSON-99853"
        val lesson = InternalContext(kind = "project_lessons", workspaceId = null,
            content = lessonContent, digest = InternalContext.digest(lessonContent)).event()
        val memoryContent = "Goal and project memory (project data):\n- STALE-GOAL-MEMORY-99853"
        val memory = InternalContext(kind = "goal_memory", workspaceId = null,
            content = memoryContent, digest = InternalContext.digest(memoryContent)).event()
        val oldCall = AgentToolCall("old-remember", "remember", """{"fact":"STALE-REMEMBER-99853"}""")
        store.save(listOf(
            AgentMessage.user("Train chess model on Kaggle"),
            lesson,
            memory,
            AgentMessage.assistant("", toolCalls = listOf(oldCall)),
            AgentMessage.tools(listOf(AgentToolResult("old-remember", "remember", """{"lines":1}"""))),
            AgentMessage.assistant("Earlier reply in the kid chat"),
        ), false, id)

        val epochDir = File(app.filesDir, "run-journal/model-epochs/${InternalContext.digest(id)}")
        epochDir.mkdirs()
        val epochs = ActionDataEpochStore(epochDir)
        val scope = ActionDataScope.capture(null, emptyList())
        assertEquals(ActionDataEpochAdmission.Live, epochs.admit("unbound", scope, safeToPin = true))
        assertNotNull(epochs.resources("unbound", routeDigest,
            EpochResource("rivet-manual", "a".repeat(64))))
        assertNotNull(epochs.resources("unbound", routeDigest,
            EpochResource("removed-project-lessons-skill", "b".repeat(64))))

        val requests = CopyOnWriteArrayList<AgentRequest>()
        val client = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                return AgentResponse(text = "Recovered reply")
            }
        }
        val vm = ChatViewModel(app, store, source, { _, _ -> client })
        try {
            withTimeout(15_000) {
                vm.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
            }
            assertTrue(vm.send("Continue the kid chat"))
            val done = withTimeout(15_000) {
                vm.uiState.first { !it.streaming && (it.error != null ||
                    it.messages.any { row -> row.text == "Recovered reply" }) }
            }
            assertNull("old chat must not be blocked by stale removed-feature pins: ${done.error}", done.error)
            assertEquals(1, requests.size)
            val wireText = requests.single().messages.joinToString("\n") { it.text }
            assertFalse("removed lesson context must stay out of the request", "STALE-LESSON-99853" in wireText)
            assertFalse("removed memory context must stay out of the request", "STALE-GOAL-MEMORY-99853" in wireText)
            assertEquals("Recovered reply", done.messages.last().text)
            val remaining = epochs.resources("unbound", routeDigest).orEmpty()
            assertTrue("stale pinned skills must be pruned: $remaining",
                remaining.none { it.name == "rivet-manual" || it.name == "removed-project-lessons-skill" })
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

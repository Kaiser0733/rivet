package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.RunContext
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.isHumanUserTurn
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CanonicalResumeJiTTest {
    @Test fun onlyTheFirstRequestOfAnExplicitResumeGetsAProgressNote() = walk(resume = true)

    @Test fun unrelatedLinkAfterReopenHasNoNoteEvenWhenOldPromptIsSentAgain() = walk(resume = false)

    private fun walk(resume: Boolean) = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.resume-scope"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        sessions.clearAutoTitle(id)
        val route = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "sample-model", manualContextWindowTokens = 64_000)
        val entered = CompletableDeferred<Unit>()
        val calls = mutableListOf<AgentRequest>()
        val provider = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                calls += request
                return when (calls.size) {
                    1, 3 -> AgentResponse(toolCalls = listOf(AgentToolCall("list-${calls.size}",
                        "list_directory", """{"path":""}""")))
                    2 -> { entered.complete(Unit); awaitCancellation() }
                    else -> AgentResponse("Done ${calls.size}")
                }
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val models = mutableListOf<ChatViewModel>()
        suspend fun open() = ChatViewModel(app, CodingSessions(app),
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(route, "fixture") },
            { _, _ -> provider }).also { vm ->
                models += vm
                withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() } }
            }
        suspend fun close(vm: ChatViewModel) {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        suspend fun completed(vm: ChatViewModel, expected: String) {
            val result = withTimeout(15_000) {
                vm.uiState.first { !it.streaming && (it.error != null || it.messages.lastOrNull()?.text == expected) }
            }
            assertNull(result.error)
        }
        try {
            val first = open()
            val task = "Inspect the samples."
            assertTrue(first.send(task))
            withTimeout(15_000) { entered.await() }
            first.pauseCurrentRun()
            val paused = withTimeout(15_000) {
                first.uiState.first { !it.streaming && it.run?.phase == RunPhase.Paused }
            }
            assertEquals(1, paused.run!!.lastCompletedStep)
            close(first)
            val resumed = open()
            val topic = "https://example.invalid/paper"
            assertTrue(if (resume) resumed.retryInterruptedTurn() else resumed.send(topic))
            completed(resumed, "Done 4")
            assertTrue(resumed.send(if (resume) topic else "Second new topic"))
            completed(resumed, "Done 5")
            assertTrue(resumed.send(task))
            completed(resumed, "Done 6")
            assertEquals(6, calls.size)
            assertTrue(calls.all { AgentContext.validGroups(it.messages) })
            val expected = if (resume) listOf(task, topic, task) else listOf(task, topic, "Second new topic", task)
            assertEquals(expected, calls.last().messages.filter { it.isHumanUserTurn }.map { it.text })
            assertEquals(listOf(0, 0, if (resume) 1 else 0, 0, 0, 0), calls.map { request ->
                request.messages.count { "Run journal" in it.text }
            })
            assertFalse(sessions.load(id).messages.any { it.internalContext?.kind == RunContext.KIND })
            assertTrue(calls.first().messages.any { "Subagents are off" in it.text })
            assertFalse(calls.first().messages.any { "Subagents are available in this chat." in it.text })
        } finally {
            models.forEach { close(it) }
            Dispatchers.resetMain()
        }
    }
}

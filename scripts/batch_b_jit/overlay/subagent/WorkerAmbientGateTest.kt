package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.agent.DirectoryRunStorage
import com.kaiser.rivet.agent.InternalContext
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.RunJournal
import com.kaiser.rivet.agent.RunPauseReason
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.Skill
import com.kaiser.rivet.agent.SkillCatalog
import com.kaiser.rivet.agent.actionIsCurrent
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.runtime.CheckpointBackend
import com.kaiser.rivet.runtime.RunCheckpointGate
import com.kaiser.rivet.storage.UserPromptChoice
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkerAmbientGateTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder() }
    private val saved = WorkerSessionStore.inMemory()
    private val original = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
        "https://one.example.invalid/v1", "fixture-model")
    private var provider = original
    private var account = "initial"
    private var pool = SubagentPoolState(entries = listOf(PoolEntry(provider.id, provider.model)))
    private var choice = UserPromptChoice.Defaults
    private val arrived = AtomicInteger()
    private val started = CompletableDeferred<Unit>()
    private var pause = false
    private var skill: Skill? = null
    private val wires = mutableListOf<AgentRequest>()

    private var beforeGate: () -> Unit = {}
    private val source = object : ProviderRuntimeSource {
        override suspend fun load() = ProviderRuntimeResult.Ready(provider, "offline")
        override suspend fun loadFor(configId: String) = load()
        override fun composerRoutePin(config: ProviderConfig): ComposerRoutePin {
            val pin = requireNotNull(super<ProviderRuntimeSource>.composerRoutePin(config))
            return pin.copy(transportFingerprint = InternalContext.digest(pin.transportFingerprint + account))
        }
    }

    @Test fun workerDoesNotReceiveUnrelatedCatalogueOnInitialOrResumedRequest() {
        restore(allowed = true) {}
        summarize(0)
    }

    @Test fun workerReceivesTheSelectedBodyOnceAndNotTheWholeCatalogue() {
        skill = Skill("review", "Review a label.", "Initial advice.")
        restore(allowed = true) {}
        summarize(1)
    }

    private fun summarize(expected: Int) {
        assertEquals(2, wires.size)
        for ((i, request) in wires.withIndex()) {
            val text = request.messages.joinToString("\n") { it.text }
            val less = request.messages.filterNot { "<available_skills>" in it.text }.joinToString("\n") { it.text }
            val normalized = less.replace(Regex("""Current time: \d{4}-\d\d-\d\d \d\d:\d\d [^"]+? \([^)"]+\)\."""), "Current time: fixture.")
            println("Worker chosen=$expected i=$i tools=${request.tools.size} estimate=${ContextBudget.estimateRequestTokens(request)} body=${text.split("Initial advice.").size - 1} catalogue=${"<available_skills>" in text} bytes=${text.toByteArray().size} less=${normalized.toByteArray().size} lessSha=${InternalContext.digest(normalized)}")
            assertEquals(expected, text.split("Initial advice.").size - 1)
            assertFalse("Internal-only body appeared", "Unrelated body." in text)
        }
        for (wire in wires) assertFalse("An unrelated catalogue appeared in the worker request",
            wire.messages.any { "<available_skills>" in it.text || "Unused label." in it.text })
    }

    private fun restore(initial: UserPromptChoice = UserPromptChoice.Defaults, allowed: Boolean = false,
                        change: () -> Unit) = scenario {
        choice = initial
        val first = supervisor()
        pause = true
        spawn(first)
        started.await()
        first.pauseAll(RunPauseReason.User)
        first.joinAll()
        val worker = first.state.value.single()
        assertEquals(RunPhase.Paused, worker.state)
        assertEquals(1, arrived.get())
        pause = false
        change()
        val second = supervisor()
        second.relaunchPaused("run")
        second.joinAll()
        assertEquals("Resume needs the same assigned recipient and prompt", if (allowed) 2 else 1, arrived.get())
        assertEquals(if (allowed) RunPhase.Done else RunPhase.Failed, saved.loadWorker(worker.id)?.state)
        assertTrue("The earlier transcript remains visible", saved.inspectTranscript(worker.id).events.isNotEmpty())
        val journal = root.walk().filter { it.isFile }.joinToString { it.readText() }
        assertFalse("Do not copy the route or credential into the journal",
            listOf("offline", "example.invalid", "Use simple words.").any { it in journal })
    }

    private fun scenario(block: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob())
        try { withTimeout(8_000) { scope.block() } } finally { scope.cancel() }
    }

    private suspend fun validate(supervisor: SubagentSupervisor) = supervisor.validateSpawn(
        if (skill == null) """{"job":"Review","brief":"Check one label."}"""
        else """{"job":"Review","brief":"Check one label.","skill":"review"}""") as SpawnValidation.Valid

    private suspend fun spawn(supervisor: SubagentSupervisor) {
        val approved = validate(supervisor)
        assertFalse(supervisor.executeSpawn(approved.brief, approved.entry, approved.skill).error)
    }

    private fun CoroutineScope.supervisor() = SubagentSupervisor(RunServices(
        workspaceId = "workspace", runId = "run", parentSessionId = "session",
        workerStore = saved, providerSource = source,
        skills = { SkillCatalog(listOfNotNull(skill, Skill("unused", "Unused label.", "Unrelated body.")), emptyList(), "unchanged-listing") },
        clientFactory = { _, _ ->
            object : ProviderClient {
                override suspend fun listModels() = emptyList<ModelInfo>()
                override suspend fun testConnection() = TestResult(true, "fixture")
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    wires += request
                    beforeGate()
                    if (actionIsCurrent()) arrived.incrementAndGet()
                    started.complete(Unit)
                    if (pause) awaitCancellation()
                    return AgentResponse(text = "Summary: Checked.\nFindings:\n- One label.\nOpen questions: none")
                }
            }
        },
        approvals = AgentApprovalGate(),
        checkpointGate = RunCheckpointGate(Backend).apply { beginTurn("workspace", "run", "session") },
        poolState = { pool }, coordinatorConfig = { provider }, promptChoice = choice,
        customPromptRecipient = CustomWorkerRecipient(provider, source.composerRoutePin(provider).transportFingerprint, source),
        parentAuthorityIsLive = { true }, workerJournal = RunJournal(DirectoryRunStorage(root)),
    ), this)

    private object Backend : CheckpointBackend {
        override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?) = "check"
        override suspend fun finishCheckpoint(workspaceId: String, id: String) = true
        override suspend fun recordCheckpointPost(workspaceId: String, id: String) {}
        override suspend fun checkpointMatchesPost(workspaceId: String, id: String) = true
        override suspend fun beginRunCheckpoint(workspaceId: String, runId: String, sequence: Int,
                                                summary: String, allowDirty: Boolean) = "ok"
        override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
    }
}

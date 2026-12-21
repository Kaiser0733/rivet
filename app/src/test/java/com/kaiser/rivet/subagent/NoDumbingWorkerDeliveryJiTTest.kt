package com.kaiser.rivet.subagent

import com.kaiser.rivet.agent.AgentApprovalGate
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.RunPhase
import com.kaiser.rivet.agent.ToolOutputStore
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
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingWorkerDeliveryJiTTest {
    @Test fun parserKeepsFindingsBeyondTheOldFifteenHundredCharCap() {
        val finding = "F".repeat(3_000)
        val claim = WorkerResultParser.parse("Summary: short\nFindings:\n- $finding\nOpen questions:\n- none")
        assertEquals(finding, claim.findings.single())
        assertFalse(claim.truncated)
    }

    @Test fun deliveryCapsMatchTheNormalToolResultBudget() {
        assertEquals(AgentLoop.MAX_TOOL_RESULT_BYTES, ResultEnvelope.MAX_AWAIT_BYTES)
        assertEquals(AgentLoop.MAX_TOOL_RESULT_BYTES, ResultEnvelope.MAX_PUSH_BYTES)
        assertTrue(ResultEnvelope.MAX_AWAIT_BYTES >= 24 * 1024)
    }

    @Test fun findingsAndOpenQuestionsSurviveAheadOfDiffTrimming() {
        val findings = (1..3).map { "finding-$it " + "f".repeat(2200) }
        val questions = listOf("open-question " + "q".repeat(2000))
        val diff = WorkerDiff("src/a.kt", "diff-" + "d".repeat(5000), 1, 1, truncated = true)
        val envelope = ResultEnvelope.build(
            workerId = "w-1",
            state = RunPhase.Done,
            claim = WorkerClaim("Done", findings = findings, openQuestions = questions),
            diff = diff,
        )

        val assembled = ResultEnvelope.assembleAwaitResult(listOf(envelope))

        assertTrue(assembled.toByteArray().size <= ResultEnvelope.MAX_AWAIT_BYTES)
        val claimed = Json.parseToJsonElement(assembled).jsonObject["workers"]!!
            .jsonArray[0].jsonObject["claimed"]!!.jsonObject
        assertEquals(findings, claimed["findings"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(questions, claimed["open_questions"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun pushedResultKeepsFindingsInsideTheRaisedPushBudget() {
        val finding = "push-finding-" + "p".repeat(3000)
        val envelope = ResultEnvelope.build("w-push", RunPhase.Done,
            WorkerClaim("Done", findings = listOf(finding), openQuestions = listOf("push-question")))

        val content = SubagentContext.resultContent("w-push", "Inspect the file", envelope)

        assertTrue(content.toByteArray().size <= ResultEnvelope.MAX_PUSH_BYTES)
        assertTrue(finding in content)
        assertTrue("push-question" in content)
    }

    @Test fun oversizedWorkerReportsCarryARetrievalIdForTheFullStoredReport() = runBlocking {
        val directory = Files.createTempDirectory("worker-report").toFile()
        try {
            val outputStore = ToolOutputStore(directory)
            val workerStore = WorkerSessionStore.inMemory()
            val config = config()
            val finding = "finding-" + "f".repeat(30_000)
            val envelope = ResultEnvelope.build("w-1", RunPhase.Done,
                WorkerClaim("Done", findings = listOf(finding), openQuestions = listOf("q-1")))
            workerStore.saveWorker(WorkerRecord(
                id = "w-1", runId = "run", parentSessionId = "session", workspaceId = "test-workspace",
                job = "Inspect", brief = "Inspect it", configId = config.id, model = config.model,
                state = RunPhase.Done, envelope = envelope,
            ))
            val supervisor = SubagentSupervisor(services(workerStore, config) { outputStore.save(it) },
                CoroutineScope(SupervisorJob()))

            val awaited = supervisor.awaitTerminal(listOf("w-1"), 0)
            val awaitedRoot = Json.parseToJsonElement(awaited).jsonObject
            val awaitedId = awaitedRoot["output_id"]?.jsonPrimitive?.content
            assertNotNull(awaited.toByteArray().size.let { "$it bytes: ${awaited.take(200)}" }, awaitedId)
            assertEquals("read_tool_output", awaitedRoot["fetch"]?.jsonPrimitive?.content)
            assertTrue(awaited.toByteArray().size <= ResultEnvelope.MAX_AWAIT_BYTES)
            assertTrue(outputStore.read(awaitedId!!)!!.let { "w-1" in it && finding in it })

            val pushed = supervisor.drainUndeliveredResults("test-workspace").single()
                .internalContext!!.content
            val pushedId = Regex("\"output_id\":\"([^\"]+)\"").find(pushed)?.groupValues?.get(1)
            assertNotNull(pushed, pushedId)
            assertTrue(pushed.toByteArray().size <= ResultEnvelope.MAX_PUSH_BYTES)
            assertTrue(outputStore.read(pushedId!!)!!.let { "w-1" in it && finding in it })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun workerBriefDoesNotPromiseAnObservationWorkersCannotMake() {
        val brief = (WorkerBrief.parse("""{"job":"j","brief":"b"}""") as BriefParse.Valid).brief
        val rendered = brief.render()
        assertFalse(rendered, "observed command result" in rendered)
        assertTrue(rendered, "cannot run commands" in rendered)
    }

    private fun config() = ProviderConfig(
        id = "c1", type = ProviderType.OpenAi, name = "OpenAI",
        baseUrl = "https://example.com", model = "gpt-4o-mini",
    )

    private fun services(store: WorkerSessionStore, config: ProviderConfig,
                         save: suspend (String) -> String?): RunServices {
        val providerSource = object : ProviderRuntimeSource {
            override suspend fun load(): ProviderRuntimeResult = ProviderRuntimeResult.Ready(config, "key")
            override suspend fun loadFor(configId: String): ProviderRuntimeResult =
                ProviderRuntimeResult.Ready(config, "key")
            override suspend fun configs(): List<ProviderConfig> = listOf(config)
        }
        val unusedClient = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection(): TestResult = TestResult(true, "ok")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit) = error("No worker runs here")
        }
        val backend = object : CheckpointBackend {
            override suspend fun beginCheckpoint(workspaceId: String, runId: String?, sessionId: String?): String = "cp"
            override suspend fun finishCheckpoint(workspaceId: String, id: String): Boolean = true
            override suspend fun recordCheckpointPost(workspaceId: String, id: String) {}
            override suspend fun checkpointMatchesPost(workspaceId: String, id: String): Boolean = true
            override suspend fun beginRunCheckpoint(workspaceId: String, runId: String, sequence: Int,
                                                    summary: String, allowDirty: Boolean): String? = "run-cp"
            override suspend fun finishRunCheckpoint(workspaceId: String, id: String) {}
        }
        return RunServices(
            workspaceId = "test-workspace", runId = "run", parentSessionId = "session",
            workerStore = store, providerSource = providerSource,
            clientFactory = { _, _ -> unusedClient },
            approvals = AgentApprovalGate(), checkpointGate = RunCheckpointGate(backend),
            storeToolResult = save,
        )
    }
}

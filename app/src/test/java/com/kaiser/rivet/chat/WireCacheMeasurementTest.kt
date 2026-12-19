package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.MemoryFormat
import com.kaiser.rivet.agent.ProjectStateFiles
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.PromptPreset
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Repeatable host measurement for the fixed three-turn workspace fixture.
 * Prints prefix bytes, stable-prefix bytes across turns and estimated input tokens per turn.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WireCacheMeasurementTest {
    @Test fun fixedThreeTurnWorkspaceWire() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.wire-measure"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                this.authority = authority
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            },
        ).get()
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.create(tree.toString()).id)
        sessions.clearAutoTitle(id)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val workspace = WorkspaceSelection(app).select(tree, flags)
        docs.nodes["guide"] = TestDocumentsProvider.Node("AGENTS.md", "root", false,
            File.createTempFile("measure-agents", ".md", app.cacheDir).apply { writeText("Follow the fixture guide.\n") })
        docs.nodes["note"] = TestDocumentsProvider.Node("note.txt", "root", false,
            File.createTempFile("measure-note", ".txt", app.cacheDir).apply { writeText("Pear tree") })
        ProjectStateFiles(workspace).saveMemory(MemoryFormat.render(listOf("Remember the pear tree.")))
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
                server.url("/v1").toString(), "test-model", manualContextWindowTokens = 64_000)
            repeat(3) {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Done $it.\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
            }
            Dispatchers.setMain(Dispatchers.Unconfined)
            val wire = OpenAiCompatibleClient(config, "fixture-only")
            val requests = mutableListOf<AgentRequest>()
            val capturing = object : ProviderClient {
                override suspend fun listModels(): List<ModelInfo> = wire.listModels()
                override suspend fun testConnection(): TestResult = wire.testConnection()
                override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                                 onDelta: (String) -> Unit): AgentResponse {
                    requests += request
                    return wire.streamAgent(request, onReasoning, onDelta)
                }
            }
            val vm = ChatViewModel(app, sessions,
                ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture-only") },
                { _, _ -> capturing })
            try {
                withTimeout(12_000) { vm.uiState.first { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() } }
                for (prompt in listOf("First prompt.", "Second prompt.", "Third prompt.")) {
                    val before = vm.uiState.value.acceptedMessageCount
                    assertTrue(vm.send(prompt))
                    withTimeout(15_000) { vm.uiState.first { !it.streaming && it.acceptedMessageCount > before } }
                }
                val bodies = List(3) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8() }
                val parsed = bodies.map { Json.parseToJsonElement(it).jsonObject }
                val messages = parsed.map { it.getValue("messages").jsonArray.map { item -> item.toString() } }
                val tools = parsed.map { it.getValue("tools").toString() }
                val toolsBytes = tools.map { it.toByteArray().size }
                val bodyBytes = bodies.map { it.toByteArray().size }
                val tokens = requests.map { ContextBudget.estimateRequestTokens(it) }
                val systemBytes = messages.map { it.first().toByteArray().size }
                val messageBytes = messages.map { list -> list.sumOf { it.toByteArray().size } }
                val emptyRequired = tools.map { Regex("\"required\":\\[\\]").findAll(it).count() }
                for (i in 0 until 3) {
                    var stableItems = 0
                    var stableBytes = 0
                    var rawCommon = 0
                    if (i > 0) {
                        while (stableItems < messages[i - 1].size && stableItems < messages[i].size &&
                            messages[i - 1][stableItems] == messages[i][stableItems]) stableItems++
                        val sameTools = tools[i - 1] == tools[i]
                        stableBytes = (if (sameTools) toolsBytes[i - 1] else 0) +
                            messages[i - 1].take(stableItems).sumOf { it.toByteArray().size }
                        val prev = bodies[i - 1].toByteArray()
                        val next = bodies[i].toByteArray()
                        while (rawCommon < minOf(prev.size, next.size) && prev[rawCommon] == next[rawCommon]) rawCommon++
                    }
                    println("MEASURE turn=${i + 1} bodyBytes=${bodyBytes[i]} systemBytes=${systemBytes[i]} " +
                        "messageBytes=${messageBytes[i]} toolsBytes=${toolsBytes[i]} msgItems=${messages[i].size} " +
                        "emptyRequired=$emptyRequired" + "".let { "" } +
                        " stableItems=$stableItems stableBytes=$stableBytes rawCommonBytes=$rawCommon " +
                        "estimatedInputTokens=${tokens[i]} messagesPrefixOk=${i == 0 || stableItems == messages[i - 1].size} " +
                        "toolsEqual=${i == 0 || tools[i] == tools[i - 1]}")
                }
                println("MEASURE summary body=[${bodyBytes.joinToString(",")}] tokens=[${tokens.joinToString(",")}] " +
                    "emptyRequiredTotal=${emptyRequired.sum()} emptyRequiredBytes=${emptyRequired.sum() * 13} " +
                    "messagesAreStrictPrefixes=${(1 until 3).all { i -> messages[i].take(messages[i - 1].size) == messages[i - 1] }}")
            } finally {
                vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
                vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
                Dispatchers.resetMain()
            }
        }
    }

    @Test fun legacyPresetClosingByteDelta() {
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "test-model")
        val tools = listOf(AgentToolDefinition("read_note", "Read the note",
            Json.parseToJsonElement("""{"type":"object","properties":{},"required":[]}""").jsonObject))
        val legacy = PromptPreset("custom-legacy-measure", "Legacy", "Legacy description line",
            "Keep this prompt text.", "Closing instructions that used to append.")
        val choice = legacy.choice()
        val system = PromptComposition.build(config, false, tools, choice).system
        val messages = listOf(AgentMessage.user("First prompt."), AgentMessage.assistant("Done."),
            AgentMessage.user("Second prompt."))
        val tokens = ContextBudget.estimateRequestTokens(
            AgentRequest(config.model, messages, system, ReasoningLevel.Default, tools))
        println("PRESET-MEASURE systemBytes=${system.toByteArray().size} " +
            "promptPresent=${system.contains("Keep this prompt text.")} " +
            "closingPresent=${system.contains("Closing instructions that used to append.")} " +
            "choiceMode=${choice.mode} estimatedTokens=$tokens system=\"${system.replace("\n", "\\n")}\"")
    }
}

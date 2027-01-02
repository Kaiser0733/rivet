package com.kaiser.rivet.storage

import android.app.Application
import androidx.lifecycle.viewModelScope
import android.graphics.Bitmap
import android.graphics.Color
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.MessageProvenance
import com.kaiser.rivet.agent.attributedMessage
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.plugin.PluginRegistry
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class AuditPrefixDiagnosticsJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val models = mutableListOf<ChatViewModel>()

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app.deleteDatabase("coding-sessions.db")
        AgentSessionStore(app).clear()
    }

    @After fun cleanup() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        models.map { it.runRegistry }.distinct().forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        models.clear()
        Dispatchers.resetMain()
    }

    // #18: When ChatViewModel falls back to replayReasoning=false on retry, usage diagnostics must record false.
    @Test fun reasoningReplayFallbackRecordsEffectiveReplayFlagInPrefixAudit() = runBlocking {
        val sessions = CodingSessions(app)
        val id = requireNotNull(sessions.load().id)
        sessions.clearAutoTitle(id)

        val config = ProviderConfig("p", ProviderType.OpenAiCompatible, "Test", "https://example.invalid/v1", "deepseek-r1")
        var calls = 0
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest,
                onReasoning: (String) -> Unit,
                onDelta: (String) -> Unit,
            ): AgentResponse {
                calls++
                return when (calls) {
                    1 -> AgentResponse(
                        text = "First answer",
                        reasoning = AgentReasoning("deepseek", "deepseek-r1", listOf(AgentReasoningBlock("Thought 1"))),
                        usage = AgentUsage(inputTokens = 1_000, outputTokens = 20, cacheReadTokens = 0),
                    )
                    2 -> {
                        assertTrue("First attempt of turn 2 should try replayReasoning=true", request.replayReasoning)
                        throw ProviderError.ProviderMessage("reasoning_content is not supported in messages", statusCode = 400)
                    }
                    else -> {
                        assertFalse("Fallback attempt should send replayReasoning=false", request.replayReasoning)
                        AgentResponse(
                            text = "Second answer",
                            usage = AgentUsage(inputTokens = 1_200, outputTokens = 20, cacheReadTokens = 200),
                        )
                    }
                }
            }
        }

        val vm = ChatViewModel(
            app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> provider },
        ).also { models += it }

        withTimeout(10_000) { vm.uiState.first { it.ready && it.currentSessionId == id } }
        assertTrue(vm.send("Turn one"))
        withTimeout(10_000) { vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "First answer" } }

        assertTrue(vm.send("Turn two"))
        withTimeout(10_000) { vm.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Second answer" } }

        val report = sessions.usage(id).diagnostics()
        assertTrue(
            "Diagnostics must report the reasoning replay boundary on the fallback turn:\n$report",
            "reasoning replay" in report,
        )
    }

    // #18: PrefixAudit must notice when actual image bytes for the same path change or vanish between turns.
    @Test fun prefixAuditDetectsWhenImageBytesChangeOrVanishAtSamePath() {
        val dir = File(app.filesDir, "audit-prefix-img").apply { mkdirs() }
        val photo = File(dir, "sample.png")
        try {
            fun writeColor(color: Int) {
                val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(color)
                photo.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            writeColor(Color.RED)
            val turn1 = listOf(AgentMessage.user("Look").copy(userImagePath = photo.absolutePath))
            val (_, state1) = PrefixAudit.evaluate(
                null, "p", "m", turn1, "sys", emptyList(), "https://example.invalid", ReasoningLevel.Default,
            )

            // Same path, different image bytes (and file length/mtime).
            writeColor(Color.BLUE)
            val turn2 = turn1 + listOf(AgentMessage.assistant("Red"), AgentMessage.user("Now?"))
            val (result2, state2) = PrefixAudit.evaluate(
                state1, "p", "m", turn2, "sys", emptyList(), "https://example.invalid", ReasoningLevel.Default,
            )
            assertTrue(
                "Changing image bytes at an existing path must flag message 0 changed (got ${result2.change})",
                result2.changed && result2.change.orEmpty().contains("message 0"),
            )

            // File vanishes before turn 3 while raw path string stays in history.
            photo.delete()
            val turn3 = turn2 + listOf(AgentMessage.assistant("Blue"), AgentMessage.user("Again?"))
            val (result3, _) = PrefixAudit.evaluate(
                state2, "p", "m", turn3, "sys", emptyList(), "https://example.invalid", ReasoningLevel.Default,
            )
            assertTrue(
                "Deleting image file at an existing path must flag message 0 changed (got ${result3.change})",
                result3.changed && result3.change.orEmpty().contains("message 0"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // #19: Intentional plugin tool-menu and explicit-resume note boundaries are clearly labelled in PrefixAudit.
    @Test fun prefixAuditLabelsIntentionalPluginAndResumeBoundaries() {
        val baseTool = AgentToolDefinition("read_file", "Read", JsonObject(emptyMap()))
        val pluginTool = PluginRegistry.definition
        val (_, sBase) = PrefixAudit.evaluate(
            null, "p", "m", listOf(AgentMessage.user("Hi")), "sys", listOf(baseTool),
            "https://example.invalid", ReasoningLevel.Default,
        )
        val (rPlugin, sPlugin) = PrefixAudit.evaluate(
            sBase, "p", "m", listOf(AgentMessage.user("Hi"), AgentMessage.assistant("Ok"), AgentMessage.user("Pack")),
            "sys", listOf(baseTool, pluginTool), "https://example.invalid", ReasoningLevel.Default,
        )
        assertTrue(rPlugin.changed)
        assertTrue(
            "Plugin tool change should be labelled as an intentional boundary: ${rPlugin.change}",
            rPlugin.change.orEmpty().contains("intentional", ignoreCase = true) &&
                rPlugin.change.orEmpty().contains("plugin_read", ignoreCase = true),
        )
        val resumeNote = attributedMessage(
            "Run journal · explicit resume only · 2027-01-02T00:00:00Z\nPrior state: paused",
            MessageProvenance.Observation,
        )
        val (_, sResumed) = PrefixAudit.evaluate(
            sPlugin, "p", "m",
            listOf(AgentMessage.user("Hi"), AgentMessage.assistant("Ok"), AgentMessage.user("Pack"), resumeNote),
            "sys", listOf(baseTool), "https://example.invalid", ReasoningLevel.Default,
        )
        val (rAfterResume, _) = PrefixAudit.evaluate(
            sResumed, "p", "m",
            listOf(AgentMessage.user("Hi"), AgentMessage.assistant("Ok"), AgentMessage.user("Pack"), AgentMessage.assistant("Resumed")),
            "sys", listOf(baseTool), "https://example.invalid", ReasoningLevel.Default,
        )
        assertTrue(rAfterResume.changed)
        assertTrue(
            "Transient resume-note removal should be labelled as an intentional resume boundary: ${rAfterResume.change}",
            rAfterResume.change.orEmpty().contains("resume", ignoreCase = true),
        )
    }
}

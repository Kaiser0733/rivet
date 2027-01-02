package com.kaiser.rivet.local

import android.app.Application
import android.content.Context
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolDefinition
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class LocalPromptFitGuardTest {
    private val readFileTool = AgentToolDefinition(
        name = "read_file",
        description = "Read a file from the workspace.",
        parameters = buildJsonObject {
            put("type", "object")
        },
    )

    private fun isolatedApp(filesDir: File): Application {
        val base = RuntimeEnvironment.getApplication()
        return object : Application() {
            init {
                attachBaseContext(base)
            }

            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = filesDir
        }
    }

    private fun fixtureEntry(
        repo: String = "fixture/llama-fit",
        toolCalling: LocalToolCalling = LocalToolCalling.Verified,
    ) = LocalModelEntry(
        name = "Llama 3.2 1B fit fixture",
        repo = repo,
        file = "local-fit-fixture.gguf",
        size = 16L,
        params = "1B",
        ramFloor = 1024,
        contextMax = 4096,
        categories = listOf(LocalCategory.Coding),
        toolCalling = toolCalling,
        blurb = "Fixture backend; no weights.",
    )

    private fun isCapacityRefusal(error: Throwable?): Boolean {
        if (error !is ProviderError) return false
        val typed = (error is ProviderError.InvalidResponse && error.detail == "local_prompt_capacity") ||
            error is ProviderError.ContextOverflow ||
            error is ProviderError.ContextUnfit
        return typed && error.text().isNotBlank()
    }

    @Test
    fun allPromptModesEnforceExactFitAtAndOneTokenOverCapacity() = runBlocking {
        val modes = listOf(
            UserPromptChoice.Defaults,
            UserPromptChoice.Blank,
            UserPromptChoice.edited(UserPromptMode.Custom, "Use  apricot examples. "),
        )
        // 4096 context minus 256 max output leaves 3840 prompt tokens before generation headroom.
        val exactRoom = 4096 - 256
        for (choice in modes) {
            val filesDir = Files.createTempDirectory("local-fit-modes-${choice.mode.name.lowercase()}-").toFile()
            val app = isolatedApp(filesDir)
            val manager = LocalModelManager(app)
            val entry = fixtureEntry(repo = "fixture/llama-${choice.mode.name.lowercase()}")
            try {
                manager.fileFor(entry).apply {
                    parentFile?.mkdirs()
                    writeBytes(ByteArray(entry.size.toInt()))
                }
                manager.install(entry, byo = false, checksumVerified = true)
                val config = manager.providerConfig(entry).copy(
                    manualContextWindowTokens = 4096,
                    manualMaxOutputTokens = 256,
                )
                var measuredTokens = exactRoom + 1
                var prefillCount = 0
                var lastMeasuredPrompt = ""
                var generated = 0
                manager.runner = object : LocalModelManager.NativeRunner {
                    override fun isAvailable() = true
                    override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(37L)
                    override fun free(model: LlamaModel) {}
                    override fun applyTemplate(
                        model: LlamaModel,
                        roles: List<String>,
                        contents: List<String>,
                        addAssistant: Boolean,
                    ) = contents.joinToString("\n", prefix = "fixture-template\n")

                    override fun promptTokens(model: LlamaModel, prompt: String): Int {
                        prefillCount++
                        lastMeasuredPrompt = prompt
                        return measuredTokens
                    }

                    override fun generate(
                        model: LlamaModel,
                        prompt: String,
                        maxTokens: Int,
                        temperature: Float,
                        topP: Float,
                        grammar: String?,
                        onToken: (String) -> Unit,
                    ): String {
                        generated++
                        assertEquals(lastMeasuredPrompt, prompt)
                        return "Answer from local fixture."
                    }
                }

                val composed = PromptComposition.build(config, false, emptyList(), choice)
                val request = AgentRequest(
                    model = config.model,
                    messages = listOf(AgentMessage.user("Hi")),
                    system = composed.system,
                    reasoning = config.reasoning,
                    tools = composed.tools,
                    localWirePrepared = composed.localWirePrepared,
                    localExactPrompt = composed.localExactPrompt,
                )
                val client = LocalProviderClient(config, manager, app)

                val refused = runCatching { client.streamAgent(request, onDelta = {}) }.exceptionOrNull()
                assertTrue(
                    "Mode ${choice.mode} one token over capacity must fail with capacity ProviderError, got $refused",
                    isCapacityRefusal(refused),
                )
                assertEquals("Mode ${choice.mode} must tokenize the templated prompt", 1, prefillCount)
                assertEquals("Mode ${choice.mode} must not invoke native generate when over capacity", 0, generated)
                assertTrue(lastMeasuredPrompt.startsWith("fixture-template\n"))
                if (choice.mode == UserPromptMode.Custom) {
                    assertEquals(1, Regex(Regex.escape(choice.text)).findAll(lastMeasuredPrompt).count())
                }

                measuredTokens = exactRoom
                val reply = client.streamAgent(request, onDelta = {})
                assertEquals("Answer from local fixture.", reply.text)
                assertEquals("Mode ${choice.mode} must tokenize again at exact capacity", 2, prefillCount)
                assertEquals("Mode ${choice.mode} must run generate at exact capacity", 1, generated)
            } finally {
                manager.close()
                filesDir.deleteRecursively()
            }
        }
    }

    @Test
    fun promptedToolFormatRetryEnforcesFitGuardAcrossAllPromptModes() = runBlocking {
        val modes = listOf(
            UserPromptChoice.Defaults,
            UserPromptChoice.Blank,
            UserPromptChoice.edited(UserPromptMode.Custom, "Prefer concise patches."),
        )
        val exactRoom = 4096 - 256
        for (choice in modes) {
            val filesDir = Files.createTempDirectory("local-fit-retry-${choice.mode.name.lowercase()}-").toFile()
            val app = isolatedApp(filesDir)
            val manager = LocalModelManager(app)
            val entry = fixtureEntry(
                repo = "fixture/prompted-${choice.mode.name.lowercase()}",
                toolCalling = LocalToolCalling.Prompted,
            )
            try {
                manager.fileFor(entry).apply {
                    parentFile?.mkdirs()
                    writeBytes(ByteArray(entry.size.toInt()))
                }
                manager.install(entry, byo = false, checksumVerified = true)
                val config = manager.providerConfig(entry).copy(
                    manualContextWindowTokens = 4096,
                    manualMaxOutputTokens = 256,
                )

                var retryTokens = exactRoom + 1
                val measuredPrompts = mutableListOf<String>()
                val grammars = mutableListOf<String?>()
                var generated = 0
                manager.runner = object : LocalModelManager.NativeRunner {
                    override fun isAvailable() = true
                    override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(41L)
                    override fun free(model: LlamaModel) {}
                    override fun applyTemplate(
                        model: LlamaModel,
                        roles: List<String>,
                        contents: List<String>,
                        addAssistant: Boolean,
                    ) = contents.joinToString("\n", prefix = "fixture-template\n")

                    override fun promptTokens(model: LlamaModel, prompt: String): Int {
                        measuredPrompts += prompt
                        return if (prompt.contains("Your previous reply could not be parsed as a tool call.")) {
                            retryTokens
                        } else {
                            exactRoom
                        }
                    }

                    override fun generate(
                        model: LlamaModel,
                        prompt: String,
                        maxTokens: Int,
                        temperature: Float,
                        topP: Float,
                        grammar: String?,
                        onToken: (String) -> Unit,
                    ): String {
                        generated++
                        grammars += grammar
                        return if (grammar == null) {
                            "<tool_call>{\"name\":\"read_file\",\"arguments\":{broken</tool_call>"
                        } else {
                            "{\"name\":\"read_file\",\"arguments\":{\"path\":\"README.md\"}}"
                        }
                    }
                }

                val composed = PromptComposition.build(config, true, listOf(readFileTool), choice)
                val request = AgentRequest(
                    model = config.model,
                    messages = listOf(AgentMessage.user("Open README.md")),
                    system = composed.system,
                    reasoning = config.reasoning,
                    tools = composed.tools,
                    localWirePrepared = composed.localWirePrepared,
                    localExactPrompt = composed.localExactPrompt,
                )
                val client = LocalProviderClient(config, manager, app)

                // Initial prompt fits at exactRoom, but the appended correction pushes retry 1 token over.
                val refused = runCatching { client.streamAgent(request, onDelta = {}) }.exceptionOrNull()
                assertTrue(
                    "Mode ${choice.mode} format retry over capacity must fail with capacity ProviderError, got $refused",
                    isCapacityRefusal(refused),
                )
                assertEquals("Mode ${choice.mode} must measure both initial and retry prompts", 2, measuredPrompts.size)
                assertTrue(measuredPrompts[1].contains("Your previous reply could not be parsed as a tool call."))
                assertEquals("Mode ${choice.mode} must stop before generating the over-capacity retry", 1, generated)

                // When the format retry fits at exact capacity, constrained generation runs and parses the call.
                measuredPrompts.clear()
                grammars.clear()
                generated = 0
                retryTokens = exactRoom
                val recovered = client.streamAgent(request, onDelta = {})
                assertEquals(2, measuredPrompts.size)
                assertEquals(2, generated)
                assertNotNull("Format retry must pass a GBNF grammar", grammars[1])
                assertEquals(listOf("read_file"), recovered.toolCalls.map { it.name })
            } finally {
                manager.close()
                filesDir.deleteRecursively()
            }
        }
    }

    @Test
    fun directLocalRequestAndFallbackTemplateEnforceFitGuard() = runBlocking {
        val filesDir = Files.createTempDirectory("local-fit-direct-").toFile()
        val app = isolatedApp(filesDir)
        val manager = LocalModelManager(app)
        val entry = fixtureEntry(repo = "fixture/direct-fallback")
        val exactRoom = 4096 - 256
        try {
            manager.fileFor(entry).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(entry.size.toInt()))
            }
            manager.install(entry, byo = false, checksumVerified = true)
            val config = manager.providerConfig(entry).copy(
                manualContextWindowTokens = 4096,
                manualMaxOutputTokens = 256,
            )
            var measuredTokens = exactRoom + 1
            var prefillCount = 0
            var lastMeasuredPrompt = ""
            var generated = 0
            manager.runner = object : LocalModelManager.NativeRunner {
                override fun isAvailable() = true
                override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(43L)
                override fun free(model: LlamaModel) {}
                // Empty template forces LocalProviderClient.fallbackPrompt to assemble the final prompt.
                override fun applyTemplate(
                    model: LlamaModel,
                    roles: List<String>,
                    contents: List<String>,
                    addAssistant: Boolean,
                ) = ""

                override fun promptTokens(model: LlamaModel, prompt: String): Int {
                    prefillCount++
                    lastMeasuredPrompt = prompt
                    return measuredTokens
                }

                override fun generate(
                    model: LlamaModel,
                    prompt: String,
                    maxTokens: Int,
                    temperature: Float,
                    topP: Float,
                    grammar: String?,
                    onToken: (String) -> Unit,
                ): String {
                    generated++
                    assertEquals(lastMeasuredPrompt, prompt)
                    return "Direct summary."
                }
            }

            // Omit localExactPrompt to match helper/title/compaction/chess callers.
            val request = AgentRequest(
                model = config.model,
                messages = listOf(AgentMessage.user("Summarize this chat")),
                system = "Write a concise title.",
                reasoning = config.reasoning,
                tools = emptyList(),
            )
            val client = LocalProviderClient(config, manager, app)

            val refused = runCatching { client.streamAgent(request, onDelta = {}) }.exceptionOrNull()
            assertTrue(
                "Direct local AgentRequest over capacity must fail with capacity ProviderError, got $refused",
                isCapacityRefusal(refused),
            )
            assertEquals(1, prefillCount)
            assertEquals(0, generated)
            assertTrue(lastMeasuredPrompt.contains("<|begin_of_text|>"))
            assertTrue(lastMeasuredPrompt.contains("Summarize this chat"))

            measuredTokens = exactRoom
            assertEquals("Direct summary.", client.streamAgent(request, onDelta = {}).text)
            assertEquals(2, prefillCount)
            assertEquals(1, generated)
        } finally {
            manager.close()
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun directLocalModelManagerGenerateEnforcesFitGuardByDefault() = runBlocking {
        val filesDir = Files.createTempDirectory("local-fit-manager-").toFile()
        val app = isolatedApp(filesDir)
        val manager = LocalModelManager(app)
        val entry = fixtureEntry(repo = "fixture/manager-direct")
        val exactRoom = 4096 - 256
        try {
            manager.fileFor(entry).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(entry.size.toInt()))
            }
            manager.install(entry, byo = false, checksumVerified = true)
            var measuredTokens = exactRoom + 1
            var prefillCount = 0
            var generated = 0
            manager.runner = object : LocalModelManager.NativeRunner {
                override fun isAvailable() = true
                override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(47L)
                override fun free(model: LlamaModel) {}
                override fun promptTokens(model: LlamaModel, prompt: String): Int {
                    prefillCount++
                    return measuredTokens
                }

                override fun generate(
                    model: LlamaModel,
                    prompt: String,
                    maxTokens: Int,
                    temperature: Float,
                    topP: Float,
                    grammar: String?,
                    onToken: (String) -> Unit,
                ): String {
                    generated++
                    return "ok"
                }
            }

            val overRefused = runCatching {
                manager.generate(entry, "templated prompt", 256, 0.7f, 0.95f, null) {}
            }.exceptionOrNull()
            assertTrue(
                "Default manager.generate over capacity must throw capacity failure, got $overRefused",
                overRefused is LocalPromptCapacityUnavailable || overRefused is LocalFailure,
            )
            assertEquals(1, prefillCount)
            assertEquals(0, generated)

            measuredTokens = 0
            val zeroRefused = runCatching {
                manager.generate(entry, "templated prompt", 256, 0.7f, 0.95f, null) {}
            }.exceptionOrNull()
            assertTrue(
                "Default manager.generate with 0 tokens must throw capacity failure, got $zeroRefused",
                zeroRefused is LocalPromptCapacityUnavailable || zeroRefused is LocalFailure,
            )
            assertEquals(2, prefillCount)
            assertEquals(0, generated)

            measuredTokens = exactRoom
            assertEquals("ok", manager.generate(entry, "templated prompt", 256, 0.7f, 0.95f, null) {})
            assertEquals(3, prefillCount)
            assertEquals(1, generated)
        } finally {
            manager.close()
            filesDir.deleteRecursively()
        }
    }
}

package com.kaiser.rivet.local

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.storage.UserPromptMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LocalExactPromptGuardTest {
    @Test fun customIsCheckedAfterTheTemplateAndNeverSilentlyTrimmed() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val manager = LocalModelManager(app)
        val entry = LocalModelEntry(
            name = "Llama 3.2 1B fixture",
            repo = "fixture/llama",
            file = "local-fixture.gguf",
            size = 16L,
            params = "1B",
            ramFloor = 1024,
            contextMax = 4096,
            categories = listOf(LocalCategory.Coding),
            toolCalling = LocalToolCalling.Verified,
            blurb = "Fixture backend; no weights.",
        )
        manager.fileFor(entry).apply { parentFile?.mkdirs(); writeBytes(ByteArray(entry.size.toInt())) }
        manager.install(entry, byo = false, checksumVerified = true)
        val config = manager.providerConfig(entry).copy(manualContextWindowTokens = 4096,
            manualMaxOutputTokens = 256)
        val choice = UserPromptChoice.edited(UserPromptMode.Custom, "Use  apricot examples. ")
        var computedTokens = 10_000
        var prefillCount = 0
        var prefill = ""
        var generated = 0
        manager.runner = object : LocalModelManager.NativeRunner {
            override fun isAvailable() = true
            override fun load(path: String, contextTokens: Int, threads: Int) = LlamaModel(37L)
            override fun free(model: LlamaModel) {}
            override fun applyTemplate(model: LlamaModel, roles: List<String>, contents: List<String>,
                                       addAssistant: Boolean) = contents.joinToString("\n", prefix = "fixture-template\n")
            override fun promptTokens(model: LlamaModel, prompt: String): Int {
                prefillCount++
                prefill = prompt
                return computedTokens
            }
            override fun generate(model: LlamaModel, prompt: String, maxTokens: Int, temperature: Float,
                                  topP: Float, grammar: String?, onToken: (String) -> Unit): String {
                generated++
                assertEquals(prefill, prompt)
                return "Answer from local fixture."
            }
        }
        try {
            val composed = PromptComposition.build(config, false, emptyList(), choice)
            val request = AgentRequest(config.model, listOf(AgentMessage.user("Hi")), composed.system,
                config.reasoning, composed.tools, localWirePrepared = composed.localWirePrepared,
                localExactPrompt = composed.localExactPrompt)
            val client = LocalProviderClient(config, manager, app)
            val refused = runCatching { client.streamAgent(request, onDelta = {}) }.exceptionOrNull() as ProviderError
            assertTrue(refused.text().contains("Shorten your prompt or choose a model"))
            assertEquals(1, prefillCount)
            assertEquals(0, generated)
            assertTrue(prefill.startsWith("fixture-template\n"))
            assertEquals(1, Regex(Regex.escape(choice.text)).findAll(prefill).count())

            computedTokens = 32
            assertEquals("Answer from local fixture.", client.streamAgent(request, onDelta = {}).text)
            assertEquals(2, prefillCount)
            assertEquals(1, generated)
        } finally { manager.close() }
    }
}

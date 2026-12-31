package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolExecutor
import com.kaiser.rivet.agent.ArchiveRecall
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.PromptComposition
import com.kaiser.rivet.browser.BrowserTools
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.UserPromptChoice
import com.kaiser.rivet.subagent.SubagentTools
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinatorBudgetTest {
    private val tools = BrowserTools.definitions + AgentToolExecutor.definitions +
        SubagentTools.definitions + ArchiveRecall.definition

    private fun config(model: String, url: String = "https://example.invalid/v1") =
        ProviderConfig(id = "baseline", name = "Baseline", type = ProviderType.OpenAiCompatible,
            baseUrl = url, model = model, manualContextWindowTokens = 16_000)

    private fun request(config: ProviderConfig, messages: List<AgentMessage> = emptyList()): AgentRequest {
        val prompt = PromptComposition.build(config, workspace = true, tools, UserPromptChoice.Defaults)
        return AgentRequest(config.model, messages, prompt.system, config.reasoning, prompt.tools)
    }

    @Test fun emptyCloudProjectLeavesAtLeastHalfOfASixteenThousandTokenWindowFree() {
        val assembled = request(config("test-model"))
        assertTrue(ContextBudget.estimateRequestTokens(assembled) < 8_000)
        assertEquals(53, assembled.tools.size)
    }

    @Test fun emptyCloudProjectPinsTheDeepSeekIdFixture() {
        assertEmptyCloudProject("deepseek-ai/DeepSeek-V4.1-Flash", expectedModelBytes = 31, expectedEstimate = 8_005)
    }

    @Test fun emptyCloudProjectPinsTheSyntheticBaseline() {
        assertEmptyCloudProject("test-model", expectedModelBytes = 10, expectedEstimate = 7_998)
    }

    private fun assertEmptyCloudProject(model: String, expectedModelBytes: Int, expectedEstimate: Long) {
        val config = config(model)
        val assembled = request(config)
        val systemBytes = assembled.system.encodeToByteArray().size
        val toolBytes = assembled.tools.sumOf {
            it.name.encodeToByteArray().size + it.description.encodeToByteArray().size +
                it.parameters.toString().encodeToByteArray().size
        }
        val reading = contextReadingForRequest(config, assembled)

        assertEquals(53, assembled.tools.size)
        assertEquals(580, systemBytes)
        assertEquals(18_186, toolBytes)
        assertEquals(expectedModelBytes, model.encodeToByteArray().size)
        assertEquals(0, ContextBudget.attachedImageCount(assembled.messages))
        assertEquals(expectedEstimate, ContextBudget.estimateRequestTokens(assembled))
        assertEquals(expectedEstimate, reading.usedTokens)
        assertEquals(16_000, reading.contextWindow)
        assertEquals(50, reading.percent)
        println("Empty coordinator fixture: system=$systemBytes UTF-8 B, tools=$toolBytes UTF-8 B, " +
            "model=$expectedModelBytes UTF-8 B, estimated tokens=${reading.usedTokens}, meter=${reading.percent}%")
    }

    @Test fun loopbackChatBodiesPreserveEarlierBytesWhenTwoMessagesAreAppended() = runTest {
        MockWebServer().use { server ->
            server.start()
            val config = config("test-model", server.url("/v1").toString())
            val client = OpenAiCompatibleClient(config, "fixture-only")

            suspend fun capture(history: List<AgentMessage>): ByteString {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: [DONE]\n\n"))
                assertEquals("ok", client.streamAgent(request(config, history)) {}.text)
                val received = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                return received.body.readByteString().also { assertEquals(received.bodySize, it.size.toLong()) }
            }

            val history = listOf(AgentMessage.user("Read café."))
            val first = capture(history)
            val second = capture(history + AgentMessage.assistant("ok") + AgentMessage.user("Quote its name."))
            assertEquals(2, server.requestCount)
            val streamedUsage = "\"stream_options\":{\"include_usage\":true}"
            assertTrue("Custom loopback route must request usage", first.utf8().contains(streamedUsage))
            fun withoutStreamOptions(body: ByteString) =
                body.utf8().replace(",$streamedUsage", "").encodeUtf8()
            val firstClean = withoutStreamOptions(first)
            val secondClean = withoutStreamOptions(second)
            val end = firstClean.indexOf("],\"tools\":".encodeUtf8())
            assertTrue("Missing boundary between messages and tool schemas", end >= 0)
            val inserted = """,{"role":"assistant","content":"ok"},{"role":"user","content":"Quote its name."}"""
            val expected = Buffer().write(firstClean.substring(0, end)).writeUtf8(inserted)
                .write(firstClean.substring(end)).readByteString()
            assertEquals(expected, secondClean)
            println("Loopback chat JSON bodies: ${firstClean.size}, ${secondClean.size} UTF-8 B; first differing byte $end")
            assertEquals("first body bytes", 22_818, firstClean.size)
            assertEquals("second body bytes", 22_898, secondClean.size)
            assertEquals("raw bytes before the append", 698, end)
            // Reverse only the reviewed run_command deltas; pin the current tools and prompt.
            fun parentDigest(request: ByteString) = withoutShizukuPowerDeltas(request.utf8())
                .replaceFirst("Run a foreground command (2 min default, 30 max) or page output_id.",
                    "Run one foreground command (up to two minutes) or page cached output with output_id.")
                .replaceFirst(""""minimum":1000,"maximum":1800000""", """"minimum":1000,"maximum":120000""")
                .replaceFirst(" shell_user=true runs as the ADB shell user (not root) when Shizuku is on.", "")
                .replaceFirst("\"shell_user\":{\"type\":\"boolean\",\"description\":\"Run as the ADB shell user (UID 2000) through Shizuku. Not root; other apps' private data stays blocked.\"},", "")
                .encodeUtf8().sha256().hex()
            println("Loopback parent digests: ${parentDigest(firstClean)}, ${parentDigest(secondClean)}")
            assertEquals("6fe39fd62f602cf1f956fdf43e618672d950282ef3d0dec5976c5b1dc51e003d", parentDigest(firstClean))
            assertEquals("ab855fd2dde0eaec68bacc65a3a90df4000bcd59b217dad5297a688df2a941bc", parentDigest(secondClean))
        }
    }
}

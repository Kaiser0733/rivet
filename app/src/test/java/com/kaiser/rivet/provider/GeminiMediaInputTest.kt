package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.MediaInput
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GeminiMediaInputTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun pdfWireRejectionRetriesAsTextAndRecordsOnlyPdf() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val file = files.newFile("attachment.dat").apply { writeText("%PDF-1.7") }
            val pdf = MediaInput(InputModality.Pdf, file.absolutePath, "application/pdf")
            val client = GeminiClient(config, "key")
            val observations = mutableListOf<Pair<InputModality, Boolean>>()
            client.onInputObserved = { _, input, accepted, _ -> observations += input to accepted }
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"PDF input is unsupported by this model"}}"""))
            server.enqueue(reply())
            val result = withTimeout(6000) { client.streamAgent(request(config, pdf)) {} }
            assertTrue(result.text.startsWith("This model rejected the pdf attachment."))
            val sent = server.body()
            assertTrue(sent.contains("application/pdf"))
            assertFalse(sent.contains(file.absolutePath))
            assertFalse(server.body().contains("application/pdf"))
            assertEquals(listOf(InputModality.Pdf to false), observations)
        }
    }

    @Test fun capableRouteSendsAudioInlineAndLearnsSuccessfulInput() = runBlocking {
        MockWebServer().use { server ->
            val config = config(server)
            val file = files.newFile("recording.dat").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val audio = MediaInput(InputModality.Audio, file.absolutePath, "audio/m4a")
            val client = GeminiClient(config, "key")
            val observations = mutableListOf<Pair<InputModality, Boolean>>()
            client.onInputObserved = { _, input, accepted, _ -> observations += input to accepted }
            server.enqueue(reply())
            assertEquals("Reviewed.", withTimeout(6000) { client.streamAgent(request(config, audio)) {} }.text)
            assertTrue(server.body().contains("audio/m4a"))
            assertEquals(listOf(InputModality.Audio to true), observations)
        }
    }

    private fun config(server: MockWebServer) = ProviderConfig(
        "gemini", ProviderType.Gemini, "Gemini", server.url("/").toString(), "gemini-2.5-pro-preview-fixture",
    )

    private fun request(config: ProviderConfig, input: MediaInput) = AgentRequest(
        config.model, listOf(AgentMessage.user("Review the attachment").copy(mediaInputs = listOf(input))),
        "", ReasoningLevel.Default, emptyList(),
    )

    private fun reply() = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
        "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Reviewed.\"}]},\"finishReason\":\"STOP\"}]}\n\n",
    )

    private fun MockWebServer.body() = requireNotNull(takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()
}

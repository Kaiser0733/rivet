package com.kaiser.rivet.agent

import com.kaiser.rivet.agent.AgentToolExecutorTest.FakeWorkspace
import com.kaiser.rivet.provider.EncodedImage
import com.kaiser.rivet.provider.ProviderError
import com.kaiser.rivet.provider.ProviderVisionAttachments
import com.kaiser.rivet.provider.VisionSupport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadVideoTest {
    @Test fun videoFramesUseTheImagePathInTimelineOrderWithoutTheStillImageCap() = runTest {
        val frames = (0 until 12).map { ProjectImageInput("clip.mp4 (0:$it)", "/cache/frame-$it.jpg") }
        val executor = AgentToolExecutor(FakeWorkspace(), readProjectVideo = {
            assertEquals("clip.mp4", it)
            ProjectVideoRead("Attached video (0:12). Frames in order: 0:00, 0:02.", 120, frames)
        })
        val call = AgentToolCall("video", "read_video", """{"path":"clip.mp4","format":"frames"}""")
        val result = executor.prepare(call).execute()
        assertFalse(result.error)
        assertEquals(frames, result.videoFrames)
        assertTrue(result.content.contains("Frames in order"))
        val message = AgentMessage.tools(listOf(result))
        val (_, images) = ProviderVisionAttachments.prepare(listOf(message), VisionSupport.Supported) {
            EncodedImage("image/jpeg", it)
        }
        assertEquals(frames.map { it.cachePath },
            ProviderVisionAttachments.toolImages(result, images).map { it.image.base64 })
    }

    @Test fun unsupportedVideoReturnsItsPathAndSizeAsAPlainResult() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace(), readProjectVideo = {
            ProjectVideoRead("This model can't watch videos.", 120)
        })
        val result = executor.prepare(AgentToolCall("video", "read_video", """{"path":"clip.mp4"}""")).execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("can't watch videos"))
        assertTrue(result.content.contains("clip.mp4"))
        assertTrue(result.content.contains("120"))
        assertTrue(result.videoFrames.isEmpty())
    }

    @Test fun malformedReadVideoCallsGetExactFeedbackAndExhaustAtTheBound() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace(), readProjectVideo = {
            error("A missing path can't reach the file reader.")
        })
        var requests = 0
        var attempts = 0
        val appended = mutableListOf<AgentMessage>()
        val failure = runCatching {
            AgentLoop(
                requestModel = { _, _, _ ->
                    if (++requests <= 4) AgentResponse(toolCalls = listOf(AgentToolCall("video-$requests", "read_video", "{}")))
                    else AgentResponse(text = "Continued")
                },
                prepareTool = { attempts++; executor.prepare(it) },
                requestApproval = { false },
            ).run(listOf(AgentMessage.user("Watch the project clip")), AgentToolExecutor.definitions,
                onMessage = { appended += it })
        }.exceptionOrNull()
        assertTrue(failure is ProviderError.InvalidResponse)
        val shown = (failure as ProviderError.InvalidResponse).text()
        assertTrue(shown, shown.contains("after 3 attempts"))
        assertTrue(shown, shown.contains("read_video: missing required argument 'path'"))
        assertEquals("initial request plus two feedback retries", 3, requests)
        assertEquals("schema-invalid calls never reach the executor", 0, attempts)
        val results = appended.flatMap { it.toolResults }
        assertEquals(3, results.size)
        assertTrue(results.all { it.error && it.content.contains("path (string)") })
    }
}

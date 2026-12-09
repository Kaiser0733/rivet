package com.kaiser.rivet.runtime

import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentFileSnapshot
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.ui.chat.presentedFilesForTurns
import com.kaiser.rivet.provider.VisionSupport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PhoneCaptureToolTest {
    private val call = AgentToolCall("id", "phone_shot", "{}")
    private fun saved(path: String) = AgentFileSnapshot(path, "", "a".repeat(64), 7)

    @Test fun reportsTheFailedProjectSaveStage() = runBlocking {
        val result = PhoneCaptureTool.prepare(call, { VisionSupport.Supported }, {
            throw java.io.IOException("Fixture could not save")
        }) { PhoneCaptureResult(path = "/cache/shot.png") }.execute()
        assertTrue(result.error)
        assertTrue(result.content.contains("\"stage\":\"project_save\""))
    }

    @Test fun attachesPngOnlyForVisionAndLabelsRivetsOwnScreen() = runBlocking {
        val capture = PhoneCaptureResult(path = "/cache/shot.png", width = 100, height = 200, rivetVisible = true)
        val supported = PhoneCaptureTool.prepare(call, { VisionSupport.Supported }, { saved("shot.png") }) { capture }.execute()
        assertEquals(capture.path, supported.imagePath)
        assertEquals("image/png", supported.imageMime)
        assertTrue(supported.content.contains("Rivet's own screen"))

        val textOnly = PhoneCaptureTool.prepare(call, { VisionSupport.Unsupported("Text only") }, { saved("shot.png") }) { capture }.execute()
        assertNull(textOnly.imagePath)
        assertTrue(textOnly.content.contains("\"vision_attached\":false"))
        assertTrue(textOnly.content.contains("The model can't view it"))
        assertTrue(textOnly.content.contains("saved in the project and shown to the user in chat"))
        val history = listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(textOnly)))
        val deliverable = presentedFilesForTurns(history).values.single().single()
        assertEquals(saved("shot.png").sha256, textOnly.presentedFiles.single().sha256)
        assertEquals("shot.png", deliverable.path)
        assertTrue(deliverable.inlineImage)
    }

    @Test fun anUnboundCaptureCannotReturnAnUnshareableCachePath() = runBlocking {
        var captured = false
        val result = PhoneCaptureTool.prepare(call, { VisionSupport.Supported }) {
            captured = true
            PhoneCaptureResult(path = "/cache/shot.png")
        }.execute()
        assertTrue(result.error)
        assertTrue(result.content.contains("phone_shot_needs_project"))
        assertFalse(captured)
    }

    @Test fun returnsTheProjectFileAndUsesTheCaptureForVision() = runBlocking {
        val capture = PhoneCaptureResult(path = "/cache/shot.png", width = 100, height = 200)
        val result = PhoneCaptureTool.prepare(call, { VisionSupport.Supported }, saveToProject = { path ->
            assertEquals(capture.path, path)
            saved("screenshot-shot.png")
        }) { capture }.execute()
        assertTrue(result.content.contains("\"path\":\"screenshot-shot.png\""))
        assertEquals(capture.path, result.imagePath)
    }

    @Test fun denialAndDismissalReturnTheCorrelatedToolResult() = runBlocking {
        for (code in listOf("phone_shot_denied", "phone_shot_cancelled")) {
            val result = PhoneCaptureTool.prepare(call, { VisionSupport.Supported }, { error("No image to save") }) {
                PhoneCaptureResult(error = code)
            }.execute()
            assertTrue(result.error)
            assertEquals(call.id, result.callId)
            assertNull(result.imagePath)
            assertTrue(result.content.contains(code))
        }
    }
}

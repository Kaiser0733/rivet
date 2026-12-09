package com.kaiser.rivet.agent

import com.kaiser.rivet.ui.chat.presentedFilesForTurns
import com.kaiser.rivet.ui.chat.TurnDeliverable
import com.kaiser.rivet.workspace.WorkspaceFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PresentedFilesTest {
    private val first = PresentedFile("docs/Plan.md", "The finished plan")
    private val second = PresentedFile("img/Flow.png", "The navigation flow")

    private val requested = listOf(first, second).map { RequestedFile(it.path, it.description) }

    @Test fun verifiesEveryFileAndUsesTheWorkspaceSpelling() = runBlocking {
        val lookups = mutableListOf<String>()
        val confirmed = verifyPresentedFiles(requested, { "a".repeat(64) }) { path ->
            lookups += path
            AgentWorkspaceEntry(path.replace("Plan.md", "Plan (1).md"), directory = false, size = 7)
        }
        assertEquals(listOf(first.path, second.path), lookups)
        val expected = listOf(first.copy(path = "docs/Plan (1).md"), second).map { it.copy(sha256 = "a".repeat(64)) }
        assertEquals(expected, confirmed)
        assertEquals(listOf(first, second), verifyPresentedFiles(requested, { throw AgentWorkspaceFailure("permission") }) {
            AgentWorkspaceEntry(it, directory = false, size = 7)
        })
    }

    @Test fun missingOrDirectoryFailsTheCallWithTheOriginalPath() = runBlocking {
        for (code in listOf("missing", "not_file")) {
            val error = runCatching {
                verifyPresentedFiles(requested, { "a".repeat(64) }) { path ->
                    if (path == second.path && code == "missing") throw AgentWorkspaceFailure("missing")
                    AgentWorkspaceEntry(path, directory = path == second.path, size = null)
                }
            }.exceptionOrNull() as PresentationFailure
            assertEquals(code, error.code)
            assertEquals(second.path, error.path)
        }
    }

    @Test fun validatesCountsAndPathsBeforeReadingAnything() = runBlocking {
        val invalid = listOf(
            emptyList(),
            List(5) { first.copy(path = "file$it") },
            listOf(first, first),
            listOf(first.copy(path = "grants/Downloads/other.md")),
            listOf(first.copy(path = "../other.md")),
            listOf(first.copy(description = "First\nSecond")),
        )
        invalid.forEach { entries ->
            val error = runCatching { verifyPresentedFiles(entries.map { RequestedFile(it.path, it.description) },
                { error("unexpected hash") }) { error("unexpected stat") } }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException || error is WorkspaceFailure)
        }
    }

    @Test fun toolMetadataSurvivesSerializationAndStaysWithItsOwnTurn() = runBlocking {
        val original = first.copy(sha256 = "a".repeat(64))
        val result = AgentToolResult("call", "present", """{"presented":1}""", presentedFiles = listOf(original))
        val restored = Json.decodeFromString<AgentToolResult>(Json.encodeToString(AgentToolResult.serializer(), result))
        val messages = listOf(
            AgentMessage.user("Write the plan"),
            AgentMessage.assistant("", listOf(AgentToolCall("call", "present", "{}"))),
            AgentMessage.tools(listOf(restored)),
            AgentMessage.assistant("Done."),
            AgentMessage.user("Draw the flow"),
            AgentMessage.assistant("", listOf(AgentToolCall("call", "present", "{}"))),
            AgentMessage.tools(listOf(restored.copy(error = true, presentedFiles = listOf(second)))),
        )
        assertEquals(mapOf(0 to listOf(TurnDeliverable(first.path, first.description))),
            presentedFilesForTurns(messages))

        val orphan = AgentMessage.tools(listOf(result.copy(presentedFiles = listOf(first.copy(sha256 = "b".repeat(64))))))
        val rows = messages + orphan
        val versions = rows.indices.flatMap { rows.recordedPresentationsAt(it) }.associate { it.path to it.sha256 }
        assertEquals(mapOf(first.path to original.sha256), versions)
        val tracker = PresentationHistory(versions::get)
        assertTrue(tracker.mark(restored).presentedFiles.single().unchanged)
        val updated = restored.copy(presentedFiles = listOf(first.copy(sha256 = "b".repeat(64))))
        assertFalse(tracker.mark(updated).presentedFiles.single().unchanged)
        assertTrue(tracker.mark(updated).presentedFiles.single().unchanged)
    }

    @Test fun aSavedScreenshotIsAnInlineDeliverableEvenWithoutModelVision() {
        val path = "captures/screen.png"
        val screenshot = AgentToolResult("shot", "phone_shot",
            """{"path":"$path","mime":"image/png","vision_attached":false}""")
        val present = AgentToolResult("present", "present", "{}",
            presentedFiles = listOf(PresentedFile(path, "Screenshot")))
        val messages = listOf(AgentMessage.user("Take a screenshot"),
            AgentMessage.assistant("", listOf(AgentToolCall("shot", "phone_shot", "{}"),
                AgentToolCall("present", "present", "{}"))),
            AgentMessage.tools(listOf(screenshot, present)), AgentMessage.assistant("Done."))

        assertEquals(listOf(path), presentedFilesForTurns(messages)[0]?.map { it.path })
        assertTrue(presentedFilesForTurns(messages).getValue(0).single().inlineImage)
    }
}

package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserConsoleBuffer
import com.kaiser.rivet.browser.BrowserConsoleLevel
import com.kaiser.rivet.runtime.BackgroundLaunch
import com.kaiser.rivet.runtime.RepositoryDiff
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDumbingTruncationJiTTest {
    @Test fun gitDiffMarksElidedLinesAndNamesTheRange() = runTest {
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(),
            gitDiff = { RepositoryDiff(true, "diff\n".repeat(10_000), true, 1) })
        val result = executor.prepare(AgentToolCall("d", "git_diff", "{}")).execute()

        assertTrue(result.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        val json = Json.parseToJsonElement(result.content).jsonObject
        val diff = json["diff"]!!.jsonPrimitive.content
        assertTrue(diff, "diff truncated" in diff && "git_diff" in diff)
        assertTrue(json["shown_lines"]!!.jsonPrimitive.int < json["total_lines"]!!.jsonPrimitive.int)
        assertTrue(json["limited"]!!.jsonPrimitive.boolean)
    }

    @Test fun searchFilesMarksClippedContextAndOmittedHits() = runTest {
        val workspace = AgentToolExecutorTest.FakeWorkspace().apply {
            searchHits = (1..120).map { index ->
                AgentSearchHit("src/${"p".repeat(120)}-$index.kt", index, "c".repeat(300))
            }
        }
        val result = AgentToolExecutor(workspace).prepare(
            AgentToolCall("s", "search_files", """{"query":"c"}""")).execute()

        assertTrue(result.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        val json = Json.parseToJsonElement(result.content).jsonObject
        val hits = json["hits"]!!.jsonArray
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.first().jsonObject["context"]!!.jsonPrimitive.content.contains("context clipped"))
        assertEquals("120", json["total_hits"]!!.jsonPrimitive.content)
        assertTrue(json["shown_hits"]!!.jsonPrimitive.int < 120)
        assertTrue(json["omitted_hits"]!!.jsonPrimitive.int > 0)
        assertTrue(json["next"]!!.jsonPrimitive.content.contains("Narrow"))
        assertTrue(json["limited"]!!.jsonPrimitive.boolean)
    }

    @Test fun spawnProcessReportsTruncationAndPointsAtProcessOutput() = runTest {
        val ctor = BackgroundLaunch::class.java.declaredConstructors.firstOrNull { it.parameterCount == 12 }
        assertTrue("BackgroundLaunch must carry truncation metadata", ctor != null)
        val launch = ctor!!.newInstance(
            "process-1", "running", "tail", "", false, true, null, null, true, false, 4096L, 0L,
        ) as BackgroundLaunch
        val executor = AgentToolExecutor(AgentToolExecutorTest.FakeWorkspace(),
            spawnProcess = { _, _, _, _ -> launch })
        val result = executor.prepare(AgentToolCall("spawn", "spawn_process",
            """{"command":"npm start"}""")).execute()

        assertFalse(result.error)
        val json = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("true", json["stdout_truncated"]!!.jsonPrimitive.content)
        assertEquals("false", json["stderr_truncated"]!!.jsonPrimitive.content)
        assertEquals("4096", json["stdout_earliest_byte"]!!.jsonPrimitive.content)
        assertTrue(json["next"]!!.jsonPrimitive.content.contains("process_output"))
    }

    @Test fun archiveConsoleAndNearbyExcerptsMarkClippedText() {
        val snippet = ArchiveRecall.sentence("The marker is " + "w".repeat(600) + ".", listOf("marker"))
        assertTrue(snippet, snippet.contains("sentence clipped"))

        val buffer = BrowserConsoleBuffer()
        val entry = buffer.add(BrowserConsoleLevel.Error, "s".repeat(300), 7, "m".repeat(900),
            "http://127.0.0.1:45179/")
        assertTrue(entry.message, entry.message.endsWith("…[clipped]"))
        assertTrue(entry.source, entry.source.endsWith("…[clipped]"))

        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val sessions = root.resolve("java/com/kaiser/rivet/storage/CodingSessions.kt").readText()
        assertTrue("Archive nearby lines must carry a clip marker", "excerpt clipped" in sessions)
    }
}

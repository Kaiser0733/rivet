package com.kaiser.rivet.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ToolPayloadJiTTest {
    private fun pair(call: AgentToolCall, content: String) = listOf(
        AgentMessage.assistant("", listOf(call)),
        AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, content, summary = "Read a page"))),
    )

    @Test fun pruningNamesTheWithheldContentAndOriginalOffsetNotTheNextPage() {
        val call = AgentToolCall("page-1", "read_file", """{"path":"Demo.kt","offset":16}""")
        val original = pair(call, """{"path":"Demo.kt","offset":16,"text":"${"x".repeat(17000)}","next_offset":17016}""") +
            AgentMessage.user("New task")
        val projected = AgentContext.pruneOldResults(original, 0)!!
        val result = projected[1].toolResults.single()
        val obj = Json.parseToJsonElement(result.content).jsonObject
        assertTrue(AgentContext.validGroups(projected))
        assertEquals("true", obj.getValue("output_pruned").toString())
        assertTrue(result.content.contains("content withheld"))
        assertEquals("page-1", obj.getValue("source_call").jsonPrimitive.content)
        assertEquals("16", obj.getValue("offset").toString())
        assertEquals("17016", obj.getValue("next_offset").toString())
        assertFalse("text" in obj)
        assertTrue(original[1].toolResults.single().content.contains("x".repeat(17000)))
        assertNull(AgentContext.pruneOldResults(projected, 0))
        assertTrue(AgentContext.summarizeInput(projected).contains("content withheld"))
    }

    @Test fun legacyPrunedReceiptsAreTaggedWithoutRewritingHistoryOrGuessingOffsets() {
        val read = AgentToolCall("same", "read_file", """{"path":"Demo.kt","offset":16}""")
        val run = AgentToolCall("same", "run_command", """{"command":"echo test"}""")
        val old = """{"output_pruned":true,"original_bytes":22000,"summary":"Read a page","next_offset":128}"""
        val source = pair(read, old) + AgentMessage.user("Next") + pair(run, old)
        for (freeze in listOf(false, true)) {
            val wire = modelMessages(source, freezeSentPrefix = freeze)
            val rows = wire.flatMap { it.toolResults }
            assertTrue(rows.all { it.content.contains("content withheld") })
            assertEquals("16", Json.parseToJsonElement(rows.first().content).jsonObject.getValue("offset").toString())
            assertFalse("offset" in Json.parseToJsonElement(rows.last().content).jsonObject)
            assertEquals(wire, modelMessages(wire, freezeSentPrefix = freeze))
            assertEquals(old, source[1].toolResults.single().content)
        }
    }

    @Test fun oldEmptyBrowserReadIsNotEvidenceOnReopen() {
        val pair = pair(AgentToolCall("old", "browser_read", "{}"), """{"title":"Menu","text":""}""")
        for (freeze in listOf(false, true)) {
            val r = modelMessages(pair, freezeSentPrefix = freeze).last().toolResults.single()
            assertTrue(r.error)
            assertEquals("old", r.callId)
            assertTrue(r.content.contains("browser_empty"))
        }
        assertFalse(pair.last().toolResults.single().error)
    }

    private suspend fun dispatch(name: String, payload: String, args: String = "{}",
                                 stored: String? = null): AgentToolResult {
        val call = AgentToolCall("read-1", name, args)
        var sent = 0
        var reads = 0
        var seen: AgentToolResult? = null
        val run = AgentLoop(
            requestModel = { messages, _, _ ->
                if (sent++ == 0) AgentResponse(toolCalls = listOf(call)) else {
                    seen = messages.flatMap { it.toolResults }.single()
                    AgentResponse(text = "Done")
                }
            },
            prepareTool = { PreparedAgentTool(call, null) {
                reads++
                AgentToolResult(call.id, call.name, payload, summary = "Read")
            } },
            requestApproval = { error("No side effects") },
            storeToolResult = { _, _ -> stored },
        ).run(listOf(AgentMessage.user("Read the fixture")), emptyList())
        val result = run.messages.flatMap { it.toolResults }.single()
        assertEquals(1, reads)
        assertEquals(2, sent)
        assertEquals("read-1", result.callId)
        assertEquals(result, seen)
        return result
    }

    @Test fun aTitleOrARefWithoutTextCannotPassForARead() = runTest {
        for (raw in listOf("", "{}", """{"text":"  ","refs":[{"ref":"a"}]}""", """{"text":null}""",
                """{"text":false}""", """{"title":"Menu"}""")) {
            val result = dispatch("browser_read", raw)
            assertTrue(result.error && result.content.contains("browser_empty"))
        }
    }

    @Test fun missingReadBodyIsNotEmptyData() = runTest {
        for (name in listOf("read_file", "read_tool_output", "browser_find", "search_files")) {
            val result = dispatch(name, "")
            assertTrue(result.error && result.content.contains("missing_read_payload"))
        }
    }

    @Test fun structuredEmptyDataAndRealBrowserTextOrHumanControlStayIntact() = runTest {
        for ((name, data) in listOf(
            "read_file" to """{"text":"","bytes":0,"eof":true}""",
            "read_tool_output" to """{"content":"","offset":2,"total_chars":2}""",
            "browser_find" to """{"hits":[]}""",
            "search_files" to """{"hits":[],"files_scanned":12}""",
            "browser_read" to """{"text":"A real menu"}""",
            "browser_read" to """{"state":"browser_user_driving","detail":"Paused"}""",
        )) {
            val result = dispatch(name, data)
            assertFalse(result.error)
            assertEquals(data, result.content)
        }
    }

    @Test fun boundResultKeepsItsBudgetAndProvidesAnExplicitReadOnlyRecovery() = runTest {
        for (stored in listOf("pinned", null)) {
            val raw = """{"text":"${"abcd".repeat(12000)}","chunk":3}"""
            val result = dispatch("browser_read", raw, """{"chunk":3}""", stored)
            val obj = Json.parseToJsonElement(result.content).jsonObject
            assertFalse(result.error)
            assertTrue(result.content.contains("content withheld"))
            assertEquals("3", obj.getValue("chunk").toString())
            assertEquals("read-1", obj.getValue("source_call").jsonPrimitive.content)
            assertTrue(result.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
            if (stored != null) {
                assertEquals("read_tool_output", obj.getValue("fetch").jsonPrimitive.content)
                assertEquals(stored, obj.getValue("output_id").jsonPrimitive.content)
            } else assertFalse("fetch" in obj)
        }
    }
}

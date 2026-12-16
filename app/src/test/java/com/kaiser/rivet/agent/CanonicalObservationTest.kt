package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserChatPage
import com.kaiser.rivet.browser.BrowserDriving
import com.kaiser.rivet.browser.BrowserUiState
import com.kaiser.rivet.runtime.ManagedProcessInfo
import com.kaiser.rivet.runtime.ManagedProcessKind
import com.kaiser.rivet.runtime.ManagedProcessStatus
import com.kaiser.rivet.storage.AgentSessionCodec
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class CanonicalObservationTest {
    private val task = AgentMessage.user("Inspect fixture").copy(
        composerTurnId = "turn-1", composerRoute = ComposerRoutePin("route", "model", "fingerprint"),
        composerWorkspaceId = "ws", composerProjectScope = ComposerProjectScope.BoundProject)
    private val facts = RuntimeSnapshot.Facts("orchard", emptyList(), AutonomyMode.Ask, false)

    private fun exchange(id: String, name: String, body: String, args: String = "{}") = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(id, name, args))),
        AgentMessage.tools(listOf(AgentToolResult(id, name, body))))

    @Test fun storageRetainsDistinctRouteAnchorsButNoneAppearOnTheWire() {
        val rows = listOf(task, task.copy(composerTurnId = "turn-2"),
            task.copy(composerRoute = task.composerRoute!!.copy(modelId = "other")))
        val loaded = AgentSessionCodec.decode(AgentSessionCodec.encode(rows).value)
        assertEquals(3, loaded.mapNotNull { RunContext.anchor(it) }.distinct().size)
        assertNull(RunContext.anchor(task.copy(composerTurnId = null)))
        assertNull(RunContext.anchor(task.copy(composerProjectScope = ComposerProjectScope.ChatOnly)))
        for (freeze in listOf(false, true)) {
            assertTrue(modelMessages(loaded, freezeSentPrefix = freeze).all { it.composerTurnId == null })
        }
    }

    @Test fun removingLocalMetadataDoesNotDisplaceTheUserOrRewriteTheFrozenPrefix() {
        val state = RuntimeSnapshot.updates(emptyList(), "ws", facts).single()
        val raw = listOf(state, task)
        val projected = modelMessages(raw, "ws", true, deferLiveSnapshots = true, snapshotAnchor = task)
        assertEquals(task.copy(composerTurnId = null), projected.last())
        val before = modelMessages(raw, "ws", true, freezeSentPrefix = true)
        val changed = RuntimeSnapshot.updates(raw, "ws", facts.copy(autonomy = AutonomyMode.BasicYolo))
        val after = modelMessages(raw + changed, "ws", true, freezeSentPrefix = true)
        assertEquals(1, changed.size)
        assertArrayEquals(AgentSessionCodec.encode(before).value.encodeToByteArray(),
            AgentSessionCodec.encode(after.take(before.size)).value.encodeToByteArray())
    }

    @Test fun onlyBoundPairedAndStillAuthorizedObservationsCanBecomeState() {
        val url = "https://sample.invalid/path?account=private"
        val browser = BrowserUiState(url = url, pageReady = true, watchSessionId = "chat",
            chatPage = BrowserChatPage(url, "private title"), agentRunActive = true)
        val job = ManagedProcessInfo("job-4", ManagedProcessKind.Background, "orchard", "private label",
            ManagedProcessStatus.Running, Instant.parse("2026-10-01T12:00:00Z").toEpochMilli())
        val rows = listOf(task) + exchange("a", "browser_open", """{"url":"$url"}""") +
            exchange("b", "spawn_process", """{"process_id":"job-4"}""")
        fun live(input: List<AgentMessage> = rows, page: BrowserUiState? = browser, chat: String? = "chat") =
            RuntimeSnapshot.live(facts, input, listOf(job), page, chat)
        val state = live()
        assertEquals("https://sample.invalid", state.browserOrigin)
        assertEquals(listOf("Background Running since 2026-10-01T12:00:00Z"), state.jobs)
        val rendered = RuntimeSnapshot.render(state, Instant.EPOCH)
        assertFalse("private" in rendered)
        assertTrue("unknown" in rendered && "quota" in rendered && "account" in rendered)
        assertNull(live(chat = "different").browserOrigin)
        assertNull(live(page = browser.copy(driving = BrowserDriving.User)).browserOrigin)
        assertNull(live(page = browser.copy(teardownRequested = true)).browserOrigin)
        assertEquals(facts, live(rows.filterNot { it.role == AgentRole.Assistant }))
        assertEquals(facts, live(listOf(task.copy(composerTurnId = "new-turn"))))
        assertEquals(facts, live(chat = null))
        val sent = listOf(task) + RuntimeSnapshot.updates(emptyList(), "ws", state)
        assertTrue(RuntimeSnapshot.updates(sent, "ws", state).isEmpty())
        val reset = RuntimeSnapshot.updates(sent, "ws", facts).single()
        assertFalse("Running" in reset.validatedContext()!!.content)
        assertFalse("sample.invalid" in reset.validatedContext()!!.content)
    }

    @Test fun legacyPayloadAndArchiveLabelsComposeWithoutMovingOrRepeatingAnyTool() {
        val old = """{"output_pruned":true,"summary":"Read fixture","original_bytes":22000,"next_offset":128}"""
        val rows = listOf(task) + exchange("a", "read_file", old, """{"path":"Demo.kt","offset":16}""") +
            exchange("b", "search_archive", old) + exchange("c", "browser_read", """{"title":"Menu","text":""}""")
        for (freeze in listOf(false, true)) {
            val sent = modelMessages(rows, freezeSentPrefix = freeze)
            val replies = sent.flatMap { it.toolResults }
            assertEquals(listOf("a", "b", "c"), replies.map { it.callId })
            assertTrue(AgentContext.validGroups(sent))
            assertTrue("content withheld" in replies[0].content)
            assertTrue("\"offset\":16" in replies[0].content)
            assertTrue("\"output_pruned\":true" in replies[0].content)
            assertTrue("not current" in replies[1].content && "content withheld" in replies[1].content)
            assertTrue(replies[2].error && "browser_empty" in replies[2].content)
            assertEquals(sent, modelMessages(sent, freezeSentPrefix = freeze))
        }
        assertEquals(old, rows[2].toolResults.single().content)
    }
}

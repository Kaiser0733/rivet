package com.kaiser.rivet.agent

import com.kaiser.rivet.browser.BrowserChatPage
import com.kaiser.rivet.browser.BrowserDriving
import com.kaiser.rivet.browser.BrowserUiState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class HContextCardJiTTest {
    private val facts = RuntimeSnapshot.Facts("orchard", emptyList(), AutonomyMode.Ask, false)
    private val task = AgentMessage.user("Inspect the public log.")
    private val url = "https://sample.invalid/user/job?version=99"
    private val page = BrowserUiState(url = url, pageReady = true, watchSessionId = "chat",
        chatPage = BrowserChatPage(url, "private title"), agentRunActive = true)
    private val call = AgentToolCall("read", "browser_read", "{}")
    private val payload = """{"url":"$url","text":"claimed: quota=0, step=90","account":"personal","version":99}"""
    private fun rows(body: String = payload) = listOf(task, AgentMessage.assistant("", listOf(call)),
        AgentMessage.tools(listOf(AgentToolResult(call.id, call.name, body))))
    private fun card(input: List<AgentMessage>, state: BrowserUiState = page) =
        RuntimeSnapshot.render(RuntimeSnapshot.live(facts, input, emptyList(), state, "chat"), Instant.EPOCH)

    @Test fun aReadIsNotProofOfJobIdentityOrOfTheAccountThatOwnsIt() {
        val read = card(rows())
        assertTrue(read, "https://sample.invalid" in read && "page text read" in read)
        assertTrue(read, "account: unknown" in read && "quota: unknown" in read)
        assertTrue(read, "run/version, queue age, step, GPU jobs: unknown." in read)
        listOf("personal", "90", "99", "private", "claimed", "/user/job").forEach { assertFalse(it in read) }
        for (other in listOf(page.copy(driving = BrowserDriving.User), page.copy(watchSessionId = "elsewhere"),
            page.copy(error = "stopped"), page.copy(teardownRequested = true), page.copy(pageReady = false))) {
            assertFalse("page text read" in card(rows(), other))
        }
        val empty = """{"url":"$url","text":" "}"""
        assertFalse("page text read" in card(rows(empty)))
        assertFalse("page text read" in card(rows() + rows(empty).drop(1)))
    }

    @Test fun exhaustedQuotaDoesNotCancelEvidenceThatARunIsActive() {
        val observed = rows("""{"url":"$url","text":"Space remaining: 0 h. Trial 42 running at step 31/50."}""")
        val live = RuntimeSnapshot.live(facts, observed, emptyList(), page, "chat")
        val projection = modelMessages(observed + RuntimeSnapshot.updates(observed, "tree", live),
            "tree", true, freezeSentPrefix = true)
        val receipt = projection.flatMap { it.toolResults }.single().content
        assertEquals(observed.last().toolResults.single().content, receipt)
        val current = projection.last().text
        assertTrue(current, "Zero quota does not mean a job stopped" in current)
        assertTrue(current, "quota: unknown" in current && "run/version, queue age, step, GPU jobs: unknown." in current)
        assertFalse("31/50" in current)
        assertEquals(facts, RuntimeSnapshot.live(live, emptyList(), emptyList(), null, null))
    }

    @Test fun aNewHumanTurnCannotRecycleThePreviousReadOrProcess() {
        val next = rows() + AgentMessage.user("New topic.")
        assertFalse("sample.invalid" in card(next))
        assertFalse("sample.invalid" in card(rows("""{"url":"$url","output_pruned":true,"text":"excerpt"}""")))
        assertFalse("sample.invalid" in card(rows().drop(1)))
    }

    private val text = "Run the focused suite."
    private fun project(path: String, body: String = text) = InternalContext(kind = "project",
        workspaceId = "tree", scope = path, content = body, digest = InternalContext.digest(body)).event()
    private val first = project("AGENTS.md")
    private val second = project("lib/AGENTS.md")
    private fun wire(rows: List<AgentMessage>) = modelMessages(rows, "tree", true, freezeSentPrefix = true)

    @Test fun identicalNestedRevisionsKeepBothScopesWithoutDoubleBillingTheirContent() {
        val initial = listOf(first, task)
        val prefix = wire(initial)
        val later = wire(initial + second + AgentMessage.user(text))
        assertEquals(prefix, later.take(prefix.size))
        assertEquals(1, later.count { it.provenance == MessageProvenance.Evidence && text in it.text })
        assertTrue(later.any { it.isHumanUserTurn && it.text == text })
        assertTrue(later.any { "lib/AGENTS.md" in it.text && InternalContext.digest(text).take(16) in it.text })
        val changed = wire(initial + second + project("AGENTS.md", "Edited."))
        assertTrue(changed.any { "Edited." in it.text })
    }

    @Test fun compactedGuidanceIsSelfContainedEvenIfItHasRepeatedBodies() {
        val snapshot = ProjectContext.projection(listOf(first, second), listOf(task), "old", "tree")
        val body = wire(snapshot + second).joinToString("\n") { it.text }
        assertEquals(1, body.split(text).size - 1)
        assertTrue("lib/AGENTS.md" in body && InternalContext.digest(text).take(16) in body)
        assertEquals(2, ProjectContext.current(snapshot, "tree").size)
    }
}

package com.kaiser.rivet.ui.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.GoalRoundSource
import com.kaiser.rivet.agent.PresentedFile
import com.kaiser.rivet.storage.AgentSessionCodec
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentedCardProjectionTest {
    private val site = listOf("index.html", "style.css", "app.js", "README.md")
    private val receipt = AgentToolResult("deliver", "present", """{"presented":4}""",
        presentedFiles = site.map { PresentedFile(it, it) })
    private val json = Json { ignoreUnknownKeys = true }

    private fun version(id: String, path: String, bytes: String, tool: String = "present",
                        description: String = path, unchanged: Boolean = false): AgentToolResult {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val file = json.decodeFromString<PresentedFile>(
            """{"path":"$path","description":"$description","sha256":"$hash","unchanged":$unchanged}""")
        val content = if (tool == "phone_shot") """{"path":"$path","vision_attached":false}""" else """{"presented":1}"""
        return AgentToolResult(id, tool, content, presentedFiles = listOf(file))
    }

    private fun exchange(result: AgentToolResult) = listOf(
        AgentMessage.assistant("", listOf(AgentToolCall(result.callId, result.name, "{}"))),
        AgentMessage.tools(listOf(result)),
    )

    private fun browserFollowUp() =
        listOf(AgentMessage.user("Make a site")) + exchange(receipt) + AgentMessage.assistant("Done.") +
            AgentMessage.user("Open it in MY browser") +
            exchange(AgentToolResult("preview", "start_preview", """{"entry":"index.html"}""")) +
            exchange(AgentToolResult("open-1", "open_url", "{}", error = true)) +
            exchange(AgentToolResult("open-2", "open_url", "{}", error = true))

    private fun paths(messages: List<AgentMessage>) =
        presentedFilesForTurns(messages).mapValues { (_, files) -> files.map { it.path } }

    private fun reopened(messages: List<AgentMessage>) =
        AgentSessionCodec.decode(AgentSessionCodec.encode(messages).value)

    @Test fun aReplayedReceiptInTheBrowserTurnCannotPresentFourCards() {
        val clean = browserFollowUp()
        assertEquals(mapOf(0 to site), paths(clean))
        assertEquals(mapOf(0 to site), paths(reopened(clean + AgentMessage.tools(listOf(receipt)))))
    }

    @Test fun unchangedBytesAtTheSamePathDoNotMakeAnotherCard() {
        val a = version("first", "index.html", "hello")
        val b = version("second", "index.html", "hello", description = "New label")
        val history = listOf(AgentMessage.user("Build")) + exchange(a) + AgentMessage.user("Show it") + exchange(b)
        assertEquals(mapOf(0 to listOf("index.html")), paths(history))

        val legacy = listOf(AgentMessage.user("First")) + exchange(receipt) + AgentMessage.user("Revised") +
            exchange(receipt.copy(callId = "revised"))
        assertEquals(mapOf(0 to site, 3 to site), paths(reopened(legacy)))
    }

    @Test fun aSameSizeEditNeedsAFreshPresentAndGetsANewCard() {
        val path = "app.js"
        val before = version("a", path, "123")
        val after = version("b", path, "124")
        val edits = listOf(AgentMessage.user("Edit it")) +
            exchange(AgentToolResult("edit", "apply_patch", """{"path":"$path"}"""))
        val ready = listOf(AgentMessage.user("Make it")) + exchange(before) + edits +
            AgentMessage.user("Show the edit") + exchange(after)
        assertEquals(mapOf(0 to listOf(path), 6 to listOf(path)),
            paths(ready + AgentMessage.user("Again") + exchange(after.copy(callId = "again"))))
    }

    @Test fun aScreenshotNeedsItsOwnCallAndOnlyNewBytesGetAnInlineCard() {
        val path = "shot.png"
        val shot = version("shot", path, "black", tool = "phone_shot")
        val changed = version("shot-new", path, "white", tool = "phone_shot")
        val history = listOf(AgentMessage.user("Capture")) + exchange(shot) +
            AgentMessage.user("Open it") + AgentMessage.tools(listOf(shot)) +
            AgentMessage.user("Capture again") + exchange(shot.copy(callId = "again")) +
            AgentMessage.user("New capture") + exchange(changed)
        val cards = presentedFilesForTurns(reopened(history))
        assertEquals(setOf(0, 8), cards.keys)
        assertTrue(cards.values.all { it.single() == TurnDeliverable(path, path, inlineImage = true) })
    }

    @Test fun reopeningKeepsEachVersionOnItsOriginalTurnOnce() {
        val file = version("p0", "notes.md", "first")
        val next = version("p1", "notes.md", "final")
        val history = listOf(AgentMessage.user("Start")) + exchange(file) +
            AgentMessage.user("Repeat") + exchange(file.copy(callId = "p2")) +
            AgentMessage.user("Finish") + exchange(next) +
            AgentMessage.user("Thanks") + AgentMessage.tools(listOf(next))
        val expected = mapOf(0 to listOf("notes.md"), 6 to listOf("notes.md"))
        assertEquals(expected, paths(history))
        assertEquals(expected, paths(reopened(history)))
    }

    @Test fun goalRoundsOwnOnlyTheFilesTheirCallsPresented() {
        fun round(n: Int) = AgentMessage.user("Continue").copy(goalRound = GoalRoundSource(n, 3))
        val plan = version("plan", "plan.md", "goal")
        val code = version("code", "main.kt", "run")
        val history = listOf(round(1)) + exchange(plan) + round(2) +
            AgentMessage.assistant("", listOf(AgentToolCall("plan", "start_preview", "{}"))) +
            AgentMessage.tools(listOf(plan)) + round(3) + exchange(code)
        assertEquals(mapOf(0 to listOf("plan.md"), 6 to listOf("main.kt")), paths(reopened(history)))
    }

    @Test fun aRepeatDoesNotGainACardWhenTheFirstTurnLeavesTheVisibleHistory() {
        val path = "large.txt"
        val first = version("first", path, "v1")
        val repeat = version("repeat", path, "v1", unchanged = true)
        val changed = version("changed", path, "v2")
        val history = listOf(AgentMessage.user("Make it")) + exchange(first) +
            List(100) { AgentMessage.user("Check $it") } + AgentMessage.user("Show it") +
            exchange(repeat) + AgentMessage.user("Updated file") + exchange(changed)
        val visible = reopened(history).takeLast(100)
        assertEquals(mapOf(visible.indexOf(AgentMessage.user("Updated file")) to listOf(path)), paths(visible))
    }
}

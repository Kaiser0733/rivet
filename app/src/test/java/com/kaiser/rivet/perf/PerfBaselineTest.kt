package com.kaiser.rivet.perf

import android.app.Application
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.alarm.AlarmScheduler
import com.kaiser.rivet.alarm.AlarmStore
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.SecretRedactor
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.ui.chat.ChatPagingWindow
import com.kaiser.rivet.ui.chat.MarkdownBlocks
import com.kaiser.rivet.ui.chat.StreamingAnswer
import com.kaiser.rivet.ui.chat.TimelineDisplayEntry
import com.kaiser.rivet.ui.chat.TurnItem
import com.kaiser.rivet.ui.chat.chatPagingPlan
import com.kaiser.rivet.ui.chat.chatPagingKey
import com.kaiser.rivet.ui.chat.foldTimelineEntries
import com.kaiser.rivet.ui.chat.segmentTurnItems
import com.kaiser.rivet.ui.chat.transcriptBodyRows
import java.lang.management.ManagementFactory
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Temporary, branch-only measurement harness. It prints numbers instead of asserting
 * timings, because the shared CI runner is not a stable phone benchmark.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class PerfBaselineTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun <T> bench(name: String, rounds: Int = 5, block: () -> T): T {
        repeat(2) { block() }
        val samples = LongArray(rounds)
        var result: T? = null
        for (i in 0 until rounds) {
            val start = System.nanoTime()
            result = block()
            samples[i] = System.nanoTime() - start
        }
        val sorted = samples.sorted()
        println("PERF|$name|median_ms=${sorted[rounds / 2] / 1_000_000.0}" +
            "|min_ms=${sorted.first() / 1_000_000.0}|max_ms=${sorted.last() / 1_000_000.0}")
        return result as T
    }

    private fun allocated(block: () -> Unit): Long {
        val bean = ManagementFactory.getThreadMXBean()
        val method = runCatching {
            bean.javaClass.methods.first { it.name == "getThreadAllocatedBytes" && it.parameterTypes.size == 1 }
        }.getOrNull() ?: return -1
        val before = method.invoke(bean, Thread.currentThread().id) as Long
        block()
        return (method.invoke(bean, Thread.currentThread().id) as Long) - before
    }

    private fun transcript(turns: Int, toolChars: Int = 900, answerChars: Int = 400): List<AgentMessage> {
        val out = ArrayList<AgentMessage>(turns * 4)
        for (turn in 0 until turns) {
            out += AgentMessage.user("Question $turn " + "u".repeat(120))
            val call = AgentToolCall("call-$turn", "read_file", "{\"path\":\"src/File$turn.kt\"}")
            out += AgentMessage.assistant("", listOf(call), reasoning = AgentReasoning(
                "fixture", "model", listOf(AgentReasoningBlock("thinking " + "t".repeat(300)))))
            out += AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
                "{\"content\":\"" + "x".repeat(toolChars) + "\"}")))
            out += AgentMessage.assistant("Answer $turn " + "a".repeat(answerChars))
        }
        return out
    }

    @Test fun measureStorageStartupAndSwitching() = runBlocking {
        val messages = transcript(100)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.save(messages, false, id)
        bench("storage.load_long_chat", 5) { CodingSessions(app).load(id) }
        bench("storage.transcriptPage_long_chat", 5) { CodingSessions(app).transcriptBefore(id) }
        bench("storage.list_sessions", 5) { CodingSessions(app).list() }

        // Many conversations, each with real events: this is the history list on startup.
        repeat(40) { index ->
            val other = checkNotNull(store.create(null).id)
            store.save(listOf(AgentMessage.user("history $index \"" + "h".repeat(80)) ,
                AgentMessage.assistant("reply $index " + "r".repeat(80))), false, other)
        }
        bench("storage.list_sessions_40", 5) { CodingSessions(app).list() }

        val loadAllocation = allocated { runBlocking { CodingSessions(app).load(id) } }
        println("PERF|storage.load_long_chat_alloc|bytes=$loadAllocation")
    }

    @Test fun measureContextEstimateAndRedaction() {
        val messages = transcript(100)
        val redactions = listOf("sk-test-secret-value-1234567890", "another-secret-token-value")
        val request = AgentRequest("model", messages, "system prompt ".repeat(100), ReasoningLevel.High,
            emptyList())
        bench("agent.serializedBytes_long_chat", 5) { AgentContext.serializedBytes(messages) }
        bench("agent.estimateRequestTokens_long_chat", 5) {
            ContextBudget.estimateRequestTokens(request)
        }
        bench("agent.redact_long_chat", 5) {
            messages.map { SecretRedactor.redact(it, redactions) }
        }
        val bytes = allocated { AgentContext.serializedBytes(messages) }
        println("PERF|agent.serializedBytes_long_chat_alloc|bytes=$bytes")
    }

    @Test fun measureTimelineProjection() {
        val messages = transcript(100)
        val projection = AgentActivityProjection()
        fun render() {
            val raw = buildList {
                projection.forEachItem(messages, emptyList(), emptyList()) { index, item -> add(index to item) }
            }
            val timeline = foldTimelineEntries(messages, raw, { it.toLong() }) { _, _ -> null }
            val plan = chatPagingPlan(timeline, TimelineDisplayEntry::chatPagingKey,
                ChatPagingWindow(8), hasOlderPages = false)
            val items = plan.visible.map { entry ->
                val message = (entry.item as? com.kaiser.rivet.agent.AgentConversationItem.Message)?.message
                val isUser = message?.role == com.kaiser.rivet.agent.AgentRole.User
                val isAnswer = message?.role == com.kaiser.rivet.agent.AgentRole.Assistant && message.text.isNotBlank()
                TurnItem(entry, isUser, isAnswer,
                    entry.item is com.kaiser.rivet.agent.AgentConversationItem.Activity)
            }
            val turns = segmentTurnItems(items, isStreaming = false, turnDurationsMs = emptyMap(),
                isInterruptedTurn = false, hasError = false)
            transcriptBodyRows(turns, emptySet(), emptyMap())
        }
        bench("chat.timelinePipeline_long_chat", 5) { render() }
        val bytes = allocated { render() }
        println("PERF|chat.timelinePipeline_long_chat_alloc|bytes=$bytes")
    }

    @Test fun measureStreamingIncrementalPaths() {
        val text = buildString {
            repeat(300) { append("Paragraph $it with some words and a little code `x = $it`.\n\n") }
            append("```kotlin\n")
            repeat(200) { append("val line$it = \"\"\"markdown body $it\"\"\"\n") }
            append("```\n")
        }
        bench("stream.answer_pages_60k", 5) {
            val answer = StreamingAnswer()
            val builder = StringBuilder()
            var at = 0
            while (at < text.length) {
                val end = minOf(at + 64, text.length)
                builder.append(text, at, end)
                answer.advance(builder.toString())
                at = end
            }
        }
        bench("stream.markdown_blocks_60k", 5) {
            val blocks = MarkdownBlocks()
            var at = 0
            while (at < text.length) {
                at = minOf(at + 64, text.length)
                blocks.forText(text.substring(0, at))
            }
        }
        bench("stream.parse_full_markdown_60k", 5) {
            com.kaiser.rivet.ui.chat.parseAssistantMarkdown(text)
        }
    }


    @Test fun measureAlarmRecovery() = runBlocking {
        val sessions = CodingSessions(app)
        val scheduler = object : AlarmScheduler {
            override fun schedule(ticket: AlarmTicket, replace: Boolean) = true
            override fun cancel(ticket: AlarmTicket, includeJob: Boolean) = Unit
        }
        val alarms = AlarmStore(sessions, scheduler)
        repeat(8) { index ->
            val session = checkNotNull(sessions.create(null).id)
            val route = ComposerRoutePin("fixture", "model", "revision-$index")
            sessions.setModelSelection(session, SessionModelSelection(route.providerId, route.modelId))
            val permit = AlarmPermit(session, route, null, sessions.userPrompt(session).revision(), AutonomyMode.Ask)
            check(alarms.enable(permit))
            val ticket = AlarmTicket(permit, System.currentTimeMillis() + 3_600_000L,
                "UTC", "check fixture $index", "epoch", null, null)
            check(alarms.arm(ticket) == null)
        }
        bench("alarm.pending_8_slots", 5) { runBlocking { AlarmStore(sessions, scheduler).pending() } }
        bench("alarm.reconcile_8_slots", 5) { runBlocking { AlarmStore(sessions, scheduler).reconcile() } }
    }

    @Test fun measureBrowserCompanionJsonAndProbeScripts() {
        val body = buildString {
            append("{\"entries\":[")
            repeat(1000) { index ->
                if (index > 0) append(',')
                append("{\"id\":$index,\"level\":\"log\",\"message\":\"").append("m".repeat(120))
                    .append("\",\"source\":\"https://example.test/app.js\",\"line\":$index}")
            }
            append("]}")
        }
        bench("companion.parse_console_1000", 5) {
            val json = org.json.JSONObject(body)
            val entries = json.optJSONArray("entries") ?: org.json.JSONArray()
            (0 until entries.length()).map { i ->
                val row = entries.optJSONObject(i) ?: org.json.JSONObject()
                row.optInt("id")
                row.optString("level")
                row.optString("message")
                row.optString("source")
                row.optInt("line")
            }
        }
        val bigScript = com.kaiser.rivet.browser.BrowserEvalPolicy.wrapScript(
            "document.body.innerText", 4096)
        bench("companion.wrap_eval_script", 5) { com.kaiser.rivet.browser.BrowserEvalPolicy.wrapScript(bigScript, 4096) }
    }
}

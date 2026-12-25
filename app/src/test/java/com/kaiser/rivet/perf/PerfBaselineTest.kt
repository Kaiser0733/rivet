package com.kaiser.rivet.perf

import android.app.Application
import com.kaiser.rivet.agent.AgentActivityProjection
import com.kaiser.rivet.agent.AgentContext
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolLifecycle
import com.kaiser.rivet.agent.AgentToolLifecycleStage
import com.kaiser.rivet.agent.AgentToolResult
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerRoutePin
import com.kaiser.rivet.alarm.AlarmPermit
import com.kaiser.rivet.alarm.AlarmScheduler
import com.kaiser.rivet.alarm.AlarmStore
import com.kaiser.rivet.alarm.AlarmTicket
import com.kaiser.rivet.agent.ContextBudget
import com.kaiser.rivet.agent.SecretRedactor
import com.kaiser.rivet.agent.ToolCallJson
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.browser.ReaderExtractor
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ContextPreparation
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.runtime.ToolchainStorage
import com.kaiser.rivet.subagent.WorkerRecord
import com.kaiser.rivet.subagent.WorkerSessionStore
import com.kaiser.rivet.ui.chat.ChatPagingWindow
import com.kaiser.rivet.ui.chat.MarkdownBlocks
import com.kaiser.rivet.ui.chat.PreviewScan
import com.kaiser.rivet.ui.chat.StreamingAnswer
import com.kaiser.rivet.ui.chat.TimelineDisplayEntry
import com.kaiser.rivet.ui.chat.TurnItem
import com.kaiser.rivet.ui.chat.chatPagingPlan
import com.kaiser.rivet.ui.chat.chatPagingKey
import com.kaiser.rivet.ui.chat.foldTimelineEntries
import com.kaiser.rivet.ui.chat.segmentTurnItems
import com.kaiser.rivet.ui.chat.transcriptBodyRows
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
        return runCatching {
            val bean = Class.forName("java.lang.management.ManagementFactory")
                .getMethod("getThreadMXBean").invoke(null)
            val beanType = Class.forName("com.sun.management.ThreadMXBean")
            val method = beanType.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
            val before = method.invoke(bean, Thread.currentThread().id) as Long
            block()
            (method.invoke(bean, Thread.currentThread().id) as Long) - before
        }.getOrDefault(-1)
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

    @Test fun measureStorageStartupAndSwitching(): Unit = runBlocking<Unit> {
        val messages = transcript(100)
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        store.save(messages, false, id)
        bench("storage.load_long_chat", 5) { runBlocking { CodingSessions(app).load(id) } }
        bench("storage.transcriptPage_long_chat", 5) { runBlocking { CodingSessions(app).transcriptBefore(id) } }
        bench("storage.list_sessions", 5) { runBlocking { CodingSessions(app).list() } }

        // Many conversations, each with real events: this is the history list on startup.
        repeat(40) { index ->
            val other = checkNotNull(store.create(null).id)
            store.save(listOf(AgentMessage.user("history $index \"" + "h".repeat(80)) ,
                AgentMessage.assistant("reply $index " + "r".repeat(80))), false, other)
        }
        bench("storage.list_sessions_40", 5) { runBlocking { CodingSessions(app).list() } }

        val loadAllocation = allocated { runBlocking { CodingSessions(app).load(id) } }
        println("PERF|storage.load_long_chat_alloc|bytes=$loadAllocation")
    }


    @Test fun measureViewModelConstructionWithToolchain(): Unit = runBlocking<Unit> {
        val root = File(app.filesDir, "toolchain")
        fun seedFiles(count: Int) {
            root.deleteRecursively()
            if (count == 0) return
            val dirs = 20
            repeat(dirs) { directory ->
                val folder = File(root, "site-packages/pkg$directory").apply { mkdirs() }
                for (index in directory until count step dirs) {
                    File(folder, "file$index.py").writeText("x".repeat(256))
                }
            }
        }
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val views = mutableListOf<ChatViewModel>()
        val registries = mutableListOf<SessionRunRegistry>()
        fun construct(): ChatViewModel {
            val registry = SessionRunRegistry(app)
            registries += registry
            return ChatViewModel(app, registry.sessions,
                ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
                { _, _ -> error("No provider client in startup benchmark") },
                runRegistry = registry).also { views += it }
        }
        try {
            seedFiles(0)
            bench("startup.viewmodel_no_toolchain", 5) { construct() }
            seedFiles(5_000)
            bench("startup.viewmodel_5000_toolchain_files", 5) { construct() }
            bench("startup.toolchain_scan_5000_files", 5) { ToolchainStorage.usedBytes(root) }
        } finally {
            views.forEach { runBlocking { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
            registries.distinct().forEach { runBlocking { it.scope.coroutineContext[Job]?.cancelAndJoin() } }
            Dispatchers.resetMain()
            root.deleteRecursively()
        }
    }

    @Test fun measureContextEstimateAndRedaction(): Unit {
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

    @Test fun measureTimelineProjection(): Unit {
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

    @Test fun measureStreamingIncrementalPaths(): Unit {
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



    @Test fun measureCompactionValidationOnOpen(): Unit = runBlocking<Unit> {
        suspend fun prepare(turns: Int): String {
            val store = CodingSessions(app)
            val id = checkNotNull(store.create(null).id)
            val history = buildList {
                repeat(turns) { turn ->
                    add(AgentMessage.user("Question $turn " + "u".repeat(180)))
                    add(AgentMessage.assistant("Answer $turn " + "a".repeat(700)))
                }
            }
            store.save(history, false, id)
            store.compact(history, history.takeLast(2), "Compacted summary for open benchmark", null, id)
            CodingSessions(app).load(id)
            return id
        }
        val small = prepare(100)
        val large = prepare(500)
        bench("storage.open_compacted_200_events", 5) { runBlocking { CodingSessions(app).load(small) } }
        bench("storage.open_compacted_1000_events", 5) { runBlocking { CodingSessions(app).load(large) } }
    }

    @Test fun measureArchiveSearch(): Unit = runBlocking<Unit> {
        val store = CodingSessions(app)
        val target = checkNotNull(store.create(null).id)
        store.save(listOf(
            AgentMessage.user("common topic needle in the target chat " + "q".repeat(200)),
            AgentMessage.assistant("common reply " + "r".repeat(200)),
        ), false, target)
        store.hasArchiveHistory(target, excludeLastUser = false)
        suspend fun seedNoise(from: Int, count: Int) {
            store.withAlarmDatabase { db ->
                val statement = db.compileStatement(
                    "INSERT INTO archive_fts(session_id,source,source_id,turn,happened_at,body) VALUES(?,?,?,?,?,?)")
                for (index in from until from + count) {
                    statement.clearBindings()
                    statement.bindString(1, "noise-session-${index % 40}")
                    statement.bindString(2, "Rivet")
                    statement.bindLong(3, index.toLong() + 1)
                    statement.bindLong(4, index.toLong())
                    statement.bindLong(5, index.toLong())
                    statement.bindString(6, "common topic noise body $index " + "n".repeat(200))
                    statement.executeInsert()
                }
            }
        }
        seedNoise(0, 4_000)
        bench("archive.has_history_4k", 5) { runBlocking { store.hasArchiveHistory(target, false) } }
        bench("archive.search_4k", 5) { runBlocking { store.searchArchive(target, listOf("common")) } }
        seedNoise(4_000, 12_000)
        bench("archive.has_history_16k", 5) { runBlocking { store.hasArchiveHistory(target, false) } }
        bench("archive.search_16k", 5) { runBlocking { store.searchArchive(target, listOf("common")) } }
    }

    @Test fun measureWorkerSave(): Unit = runBlocking<Unit> {
        val store = WorkerSessionStore(app)
        fun worker(id: String) = WorkerRecord(
            id = id, runId = "run-$id", parentSessionId = "session", workspaceId = null,
            job = "Fixture", brief = "Fixture", configId = "cfg", model = "model",
            modelLabel = "Fixture model",
        )
        suspend fun seed(id: String, count: Int): MutableList<AgentMessage> {
            store.saveWorker(worker(id))
            val messages = buildList {
                repeat(count) { index ->
                    add(AgentMessage.user("Worker question $index " + "w".repeat(120)))
                    add(AgentMessage.assistant("Worker answer $index " + "a".repeat(500)))
                }
            }.toMutableList()
            store.saveMessages(id, messages, interrupted = true)
            return messages
        }
        val small = seed("worker-small", 100)
        val large = seed("worker-large", 800)
        bench("worker.save_at_100", 5) {
            runBlocking {
                val next = AgentMessage.assistant("next small " + "s".repeat(300))
                small += next
                store.saveMessages("worker-small", small, interrupted = true)
            }
        }
        bench("worker.save_at_800", 5) {
            runBlocking {
                val next = AgentMessage.assistant("next large " + "l".repeat(300))
                large += next
                store.saveMessages("worker-large", large, interrupted = true)
            }
        }
    }


    private val fixtureProvider = object : ProviderClient {
        override suspend fun listModels(): List<ModelInfo> = emptyList()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
            onDelta: (String) -> Unit) = AgentResponse(text = "fixture")
    }

    @Test fun measureContextPreparationRedactionReuse(): Unit {
        val messages = transcript(100)
        val config = ProviderConfig("provider", ProviderType.OpenAi, "Fixture",
            "https://example.invalid", "fixture")
        val preparation = ContextPreparation(
            store = null, sessionId = null, client = fixtureProvider, config = config,
            turnId = "turn-bench", initialSummary = "", useRequestEstimate = true,
            redactions = listOf("sk-test-secret-value-1234567890", "another-secret-token-value"),
        ) { rows, system -> AgentRequest("model", rows, system, ReasoningLevel.Default, emptyList()) }
        bench("context.requestFor_10x_long_chat", 3) {
            repeat(10) { preparation.requestFor(messages) }
        }
    }

    @Test fun measureUsageRecord(): Unit = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        val id = checkNotNull(sessions.create(null).id)
        val messages = transcript(100)
        var turn = 0
        bench("storage.recordUsage_long_chat", 5) {
            runBlocking {
                val current = turn++
                sessions.recordUsage(id, "turn-$current", "provider", "model",
                    AgentUsage(inputTokens = 4000, outputTokens = 100), messages, "system",
                    emptyList(), "https://example.invalid", ProviderType.OpenAi, ReasoningLevel.Default)
            }
        }
    }

    @Test fun measureProviderReplayParsing(): Unit {
        val calls = (0 until 100).map { index ->
            AgentToolCall("replay-$index", "write_file",
                "{\"path\":\"src/File$index.kt\",\"content\":\"${"x".repeat(20_000)}\"}")
        }
        bench("provider.replayText_100_20kb", 3) {
            calls.forEach { ToolCallJson.replayText(it.arguments) }
        }
    }

    @Test fun measureAlarmRecovery(): Unit = runBlocking<Unit> {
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



    private fun toolBatch(calls: Int): Pair<List<AgentMessage>, List<AgentToolCall>> {
        val list = (0 until calls).map { index ->
            AgentToolCall("batch-$index-$calls", "read_file", "{\"path\":\"src/File$index.kt\"}")
        }
        val messages = listOf(
            AgentMessage.user("Inspect these files"),
            AgentMessage.assistant("", list),
            AgentMessage.tools(list.map { call ->
                AgentToolResult(call.id, call.name, "{\"path\":\"src/File.kt\",\"content\":\"${"x".repeat(600)}\"}")
            }),
        )
        return messages to list
    }

    @Test fun measureActivityProjectionLifecycle(): Unit {
        fun run(calls: Int) {
            val (messages, batch) = toolBatch(calls)
            val projection = AgentActivityProjection()
            val live = ArrayList<AgentToolLifecycle>()
            projection.forEachItem(messages, emptyList(), emptyList()) { _, _ -> }
            for (call in batch) {
                val key = AgentToolLifecycle.keyFor(call.id)
                for (stage in listOf(AgentToolLifecycleStage.Started, AgentToolLifecycleStage.Completed)) {
                    live.removeAll { it.correlationKey == key }
                    live += AgentToolLifecycle(key, stage)
                    projection.forEachItem(messages, live, emptyList()) { _, _ -> }
                }
            }
        }
        bench("chat.activity_lifecycle_8", 3) { run(8) }
        bench("chat.activity_lifecycle_32", 3) { run(32) }
        val bytes8 = allocated { run(8) }
        val bytes32 = allocated { run(32) }
        println("PERF|chat.activity_lifecycle_alloc|bytes8=$bytes8|bytes32=$bytes32")
    }

    @Test fun measureThinkingPreviewScan(): Unit {
        val chain = "word ".repeat(6_000)
        val paragraphs = buildString { repeat(500) { append("word ".repeat(60)); append("\n\n") } }
        fun advance(text: String) {
            val scan = PreviewScan()
            var at = 0
            while (at < text.length) {
                at = minOf(at + 64, text.length)
                scan.advance(text.substring(0, at))
            }
        }
        bench("stream.thinking_preview_30k_single_paragraph", 3) { advance(chain) }
        bench("stream.thinking_preview_30k_paragraphs", 3) { advance(paragraphs) }
    }

    @Test fun measureBrowserReaderExtraction(): Unit {
        val html = buildString {
            append("<html><body><article>")
            repeat(2_000) { index ->
                append("<p>Paragraph $index ").append("word ".repeat(20)).append("</p>")
            }
            append("</article></body></html>")
        }
        val text = buildString {
            repeat(4_000) { index -> append("Paragraph $index ").append("word ".repeat(20)).append("\n\n") }
        }
        bench("browser.extract_html_2000_paragraphs", 3) {
            ReaderExtractor.extract(html, "https://example.test/article", visibleOnly = true)
        }
        bench("browser.chunk_text_4k_paragraphs", 5) { ReaderExtractor.chunk(text) }
        bench("browser.find_text_4k_paragraphs", 5) { ReaderExtractor.findDetailed(text, "paragraph") }
    }

    @Test fun measureBrowserCompanionJsonAndProbeScripts(): Unit {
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
        val expression = "document.body.innerText" + " ".repeat(4_000) + "x"
        bench("companion.wrap_eval_script", 5) {
            com.kaiser.rivet.browser.BrowserEvalPolicy.wrapScript(expression, 4096)
        }
    }
}

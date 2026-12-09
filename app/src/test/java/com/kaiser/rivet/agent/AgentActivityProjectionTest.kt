package com.kaiser.rivet.agent

import com.kaiser.rivet.subagent.WorkerRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentActivityProjectionTest {
    @Test fun anInterruptedReasoningOnlyMessageStillReachesTheTranscript() {
        val reasoning = AgentReasoning("deepseek", "deepseek-chat",
            listOf(AgentReasoningBlock("Read the parser.", null)))
        val projected = AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", reasoning = reasoning, interrupted = true),
        )).single() as AgentConversationItem.Message

        assertEquals("Read the parser.", requireNotNull(projected.message.reasoning).text)
        assertTrue(projected.message.interrupted)

        val history = listOf(AgentMessage.user("One"), AgentMessage.assistant("", reasoning = reasoning),
            AgentMessage.assistant("", listOf(AgentToolCall("r", "present", "{}"))),
            AgentMessage.tools(listOf(AgentToolResult("r", "present", "{}"))), AgentMessage.user("Two"))
        val indices = mutableListOf<Int>()
        AgentActivityProjection().forEachItem(history, emptyList(), emptyList()) { index, _ -> indices += index }
        assertEquals(listOf(0, 1, 2, 4), indices)
    }

    @Test fun interruptedWorkerAwaitShowsTheFailureAndLinksItsWorker() {
        val spawn = AgentToolCall("start", "spawn_subagent", """{"job":"Inspect"}""")
        val wait = AgentToolCall("wait", "await_subagents", "{}")
        val transcript = listOf(
            AgentMessage.user("Delegate"),
            AgentMessage.assistant("", toolCalls = listOf(spawn)),
            AgentMessage.tools(listOf(AgentToolResult(spawn.id, spawn.name, """{"worker_id":"worker-1"}"""))),
            AgentMessage.assistant("", toolCalls = listOf(wait)),
        )
        val recovered = requireNotNull(com.kaiser.rivet.storage.InterruptedTurnRecovery.pendingResult(transcript))
        val await = AgentActivityProjection.conversation(transcript + recovered)
            .filterIsInstance<AgentConversationItem.Activity>().last().group.operations.single()
        org.junit.Assert.assertEquals(ActivityOutcome.Failed, await.outcome)
        org.junit.Assert.assertEquals("worker-1", await.workerId)
        org.junit.Assert.assertEquals("Rivet closed before this worker returned a result.", await.outcomeDetail)
    }

    @Test fun spawnedWorkerShowsTheTaskAndTheResolvedModel() {
        val call = AgentToolCall("spawn", "spawn_subagent", """{"job":"Inspect docs","model":"auto"}""")
        val result = AgentToolResult("spawn", call.name,
            """{"worker_id":"w-1","state":"waiting","model_label":"DeepSeek V4.1 Flash"}""")
        val messages = listOf(AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(result)))
        val operation = AgentActivityProjection.conversation(messages)
            .filterIsInstance<AgentConversationItem.Activity>().single().group.operations.single()

        assertEquals("Start worker", operation.title)
        assertEquals("Inspect docs\nDeepSeek V4.1 Flash", operation.detail)
    }

    @Test fun anAwaitBatchUsesTheMatchingWorkerAndEarlierSpawnForEachRow() {
        val spawn = AgentToolCall("spawn", "spawn_subagent", """{"job":"Inspect docs"}""")
        val await = AgentToolCall("await", "await_subagents", """{"ids":["w-1","w-2"]}""")
        val messages = listOf(
            AgentMessage.assistant("", listOf(spawn)),
            AgentMessage.tools(listOf(AgentToolResult("spawn", spawn.name,
                """{"worker_id":"w-1","model_label":"DeepSeek V4.1 Flash"}"""))),
            AgentMessage.assistant("", listOf(await)),
            AgentMessage.tools(listOf(AgentToolResult("await", await.name,
                """{"workers":[{"worker_id":"w-1"}],"timed_out":["w-2"]}"""))),
        )
        val w2 = WorkerRecord("w-2", "run", "chat", "project", "Check examples", "",
            configId = "cloud", model = "m", modelLabel = "Example model")
        val groups = AgentActivityProjection.conversation(messages, workers = listOf(w2))
            .filterIsInstance<AgentConversationItem.Activity>().map { it.group }

        assertEquals("w-1", groups.first().operations.single().workerId)
        assertEquals(listOf("w-1", "w-2"), groups.last().operations.map { it.workerId })
        assertEquals(listOf("Inspect docs\nDeepSeek V4.1 Flash", "Check examples\nExample model"),
            groups.last().operations.map { it.detail })
    }

    @Test fun liveLifecycleCorrelationStaysFixedSizeForLargeProviderIds() {
        val providerId = "opaque-" + "x".repeat(100_000)
        val key = AgentToolLifecycle.keyFor(providerId)
        assertEquals(64, key.length)
        assertFalse(key.contains(providerId))
        val groupKey = AgentToolLifecycle.groupKeyFor(sequenceOf(providerId, "tool-id-2"))
        assertEquals(64, groupKey.length)
        assertFalse(groupKey.contains(providerId))
    }

    @Test fun groupsCorrelatedReadsEditsCreatesAndCommands() {
        val calls = listOf(
            AgentToolCall("r1", "read_file", """{"path":"src/Main.kt"}"""),
            AgentToolCall("r2", "read_file", """{"path":"src/Auth.kt"}"""),
            AgentToolCall("e1", "write_file", """{"path":"src/Main.kt","expected_sha256":"secret-hash"}"""),
            AgentToolCall("c1", "run_command", """{"command":"./gradlew test"}"""),
        )
        val results = listOf(
            AgentToolResult("r1", "read_file", """{"path":"src/Main.kt","sha256":"private-hash","text":"private source"}"""),
            AgentToolResult("r2", "read_file", """{"path":"src/Auth.kt","sha256":"private-hash"}"""),
            AgentToolResult("e1", "write_file", """{"path":"src/Main.kt","sha256":"private-hash"}"""),
            AgentToolResult("c1", "run_command", """{"exit_code":0,"stdout":"ok","sync":"ok"}"""),
        )
        val items = AgentActivityProjection.conversation(listOf(
            AgentMessage.user("Fix and test"), AgentMessage.assistant("I will inspect and edit.", calls,
                transportState = "private provider reasoning"),
            AgentMessage.tools(results),
        ))
        assertEquals(3, items.size)
        assertTrue(items[1] is AgentConversationItem.Message)
        assertEquals(null, (items[1] as AgentConversationItem.Message).message.transportState)
        val group = (items[2] as AgentConversationItem.Activity).group
        assertEquals("Read 2 files · Edited 1 file · Ran 1 command", group.summary)
        assertEquals(listOf(ActivityOutcome.Completed, ActivityOutcome.Completed,
            ActivityOutcome.Completed, ActivityOutcome.Completed), group.operations.map { it.outcome })
        val rendered = group.operations.joinToString(" ") { "${it.title} ${it.detail} ${it.outcomeDetail.orEmpty()}" }
        assertFalse(rendered.contains("private-hash"))
        assertFalse(rendered.contains("secret-hash"))
        assertFalse(rendered.contains("private source"))
        assertFalse(group.id.contains("r1"))
    }

    @Test fun distinguishesCommandFailureDenialBlockingAndUnresolvedCalls() {
        val calls = listOf(
            AgentToolCall("run", "run_command", """{"command":"false"}"""),
            AgentToolCall("deny", "delete_path", """{"path":"old.txt"}"""),
            AgentToolCall("block", "run_command", """{"command":"pwd"}"""),
            AgentToolCall("unknown", "read_file", """{"path":"unfinished.txt"}"""),
        )
        val results = listOf(
            AgentToolResult("run", "run_command", """{"exit_code":7,"sync":"ok"}"""),
            AgentToolResult("deny", "delete_path", """{"error":"denied"}""", error = true),
            AgentToolResult("block", "run_command", """{"error":"workspace_unavailable"}""", error = true),
        )
        val callsMessage = AgentMessage.assistant("", calls)
        val items = AgentActivityProjection.conversation(listOf(callsMessage, AgentMessage.tools(results)))
        val group = (items.single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Failed, group.operations[0].outcome)
        assertEquals("Exit 7", group.operations[0].outcomeDetail)
        assertEquals(ActivityOutcome.Denied, group.operations[1].outcome)
        assertEquals(ActivityOutcome.Blocked, group.operations[2].outcome)
        assertEquals(ActivityOutcome.Unknown, group.operations[3].outcome)
        assertEquals("Outcome unknown", group.operations[3].outcomeDetail)
        assertFalse(group.summary.contains("Deleted"))
        assertFalse(group.summary.contains("Ran"))
        assertTrue(group.summary.contains("Denied"))
        assertTrue(group.summary.contains("Failed"))
    }

    @Test fun aFailedToolShowsItsRealErrorInTheResultCard() {
        val call = AgentToolCall("bad", "write_file", """{"path":"."}""")
        val result = AgentToolResult("bad", "write_file",
            """{"error":"invalid_path","required_action":"Use a workspace-relative path."}""",
            error = true, summary = "Failed  write_file")
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(result))))
            .single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Failed, group.operations.single().outcome)
        assertEquals("Use a workspace-relative path.", group.operations.single().outcomeDetail)
    }

    @Test fun projectsDownloadsAndPreviewsWithoutUrlsTokensOrProviderSyntax() {
        val calls = listOf(
            AgentToolCall("download", "download_file",
                """{"url":"https://example.test/file?token=ultra-secret","path":"assets/icon.svg"}"""),
            AgentToolCall("preview", "start_preview", """{"entry":"site/index.html","root":"site"}"""),
            AgentToolCall("long", "run_command", """{"command":"curl -u alice:secret https://user:pass@example.test/file; echo sk-abcdefghijklmnopqrstuvwxyz1234567890 ${"x".repeat(400)}"}"""),
        )
        val results = listOf(
            AgentToolResult("download", "download_file", """{"path":"assets/icon.svg","sha256":"${"a".repeat(64)}","size":12}"""),
            AgentToolResult("preview", "start_preview", """{"url":"http://127.0.0.1:43210/","state":"running","entry":"site/index.html"}"""),
            AgentToolResult("long", "run_command", """{"exit_code":0}"""),
        )
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", calls), AgentMessage.tools(results)))
            .single() as AgentConversationItem.Activity).group
        val text = group.operations.joinToString(" ") { "${it.title} ${it.detail}" }
        assertTrue(text.contains("assets/icon.svg"))
        assertTrue(text.contains("site/index.html"))
        assertFalse(text.contains("ultra-secret"))
        assertFalse(text.contains("alice:secret"))
        assertFalse(text.contains("user:pass"))
        assertFalse(text.contains("127.0.0.1"))
        assertFalse(text.contains("never-render"))
        assertFalse(text.contains("sk-abcdefghijklmnopqrstuvwxyz"))
        assertTrue(group.operations.last().detail.length <= 260)
    }

    @Test fun liveLifecycleOverlaysOnlyCurrentObservableToolState() {
        val call = AgentToolCall("live", "run_command", """{"command":"pwd"}""")
        val items = AgentActivityProjection.conversation(
            listOf(AgentMessage.assistant("", listOf(call))),
            listOf(AgentToolLifecycle(AgentToolLifecycle.keyFor(call.id), AgentToolLifecycleStage.Started)),
        )
        val group = (items.single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Running, group.operations.single().outcome)
        assertEquals("Run 1 command (Running)", group.summary)

        val restarted = AgentActivityProjection.conversation(listOf(AgentMessage.assistant("", listOf(call))))
        assertEquals(ActivityOutcome.Unknown,
            (restarted.single() as AgentConversationItem.Activity).group.operations.single().outcome)
    }

    @Test fun structuredDownloadFailureCannotBecomeCompletedWhenErrorFlagIsMissing() {
        val call = AgentToolCall("download", "download_file",
            """{"url":"https://example.test/file","path":"existing.txt"}""")
        val result = AgentToolResult(call.id, call.name, """{"error":"destination_exists"}""", error = false)
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", listOf(call)), AgentMessage.tools(listOf(result))))
            .single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Failed, group.operations.single().outcome)
        assertEquals("Download 1 file (Failed)", group.summary)
    }

    @Test fun completionTelemetryAloneCannotClaimDownloaded() {
        val call = AgentToolCall("download", "download_file", """{"path":"target.txt"}""")
        val group = (AgentActivityProjection.conversation(listOf(AgentMessage.assistant("", listOf(call))),
            listOf(AgentToolLifecycle(AgentToolLifecycle.keyFor(call.id), AgentToolLifecycleStage.Completed)))
            .single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Running, group.operations.single().outcome)
        assertEquals("Download 1 file (Running)", group.summary)
    }

    @Test fun incompleteDownloadReceiptCannotClaimSuccess() {
        val call = AgentToolCall("download", "download_file", """{"path":"target.txt"}""")
        val result = AgentToolResult(call.id, call.name, """{"path":"target.txt"}""")
        val group = (AgentActivityProjection.conversation(listOf(AgentMessage.assistant("", listOf(call)),
            AgentMessage.tools(listOf(result)))).single() as AgentConversationItem.Activity).group
        assertEquals(ActivityOutcome.Unknown, group.operations.single().outcome)
        assertFalse(group.summary.contains("Downloaded"))
    }

    @Test fun malformedArgumentAndResultFieldsRemainSafeToDisplay() {
        val calls = listOf(
            AgentToolCall("read", "read_file", """{"path":{"unexpected":"value"}}"""),
            AgentToolCall("run", "run_command", """{"command":[]}"""),
        )
        val results = listOf(
            AgentToolResult("read", "read_file", """{"error":"invalid_arguments"}""", error = true),
            AgentToolResult("run", "run_command", """{"error":"invalid_arguments","exit_code":{}}""", error = true),
        )
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", calls), AgentMessage.tools(results)))
            .single() as AgentConversationItem.Activity).group
        assertTrue(group.operations.all { it.detail.isEmpty() && it.outcome == ActivityOutcome.Failed })
        assertTrue(group.operations.last().outcomeDetail!!.contains("JSON"))
        assertFalse(group.summary.contains("Ran"))
    }

    @Test fun browserToolsGetRealTitlesAndDetails() {
        val calls = listOf(
            AgentToolCall("open", "browser_open", """{"url":"https://example.test/"}"""),
            AgentToolCall("eval", "browser_eval", """{"expression":"document.title"}"""),
            AgentToolCall("key", "browser_key", """{"key":"ArrowUp"}"""),
            AgentToolCall("wait", "browser_wait_for", """{"text":"Ready","network_idle":true}"""),
            AgentToolCall("status", "browser_status", "{}"),
        )
        val results = calls.map { AgentToolResult(it.id, it.name, "{}") }
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", calls), AgentMessage.tools(results)))
            .single() as AgentConversationItem.Activity).group
        val rendered = group.operations.joinToString(" ") { "${it.title} ${it.detail}" }
        assertTrue(rendered.contains("Browser"))
        assertTrue(rendered.contains("document.title"))
        assertTrue(rendered.contains("ArrowUp"))
        assertTrue(rendered.contains("network_idle"))
        assertFalse(rendered.contains("Project operation"))
    }
    @Test fun aCompactionNoticeBecomesAVisibleSystemRow() {
        val items = AgentActivityProjection.conversation(listOf(
            AgentMessage.user("hi"), InternalContext.compactionNotice(null)))
        assertEquals(2, items.size)
        val notice = items[1] as AgentConversationItem.SystemNotice
        assertEquals(CompactionNotice.TEXT, notice.text)
    }

    @Test fun backgroundProcessToolsGetRealTitlesAndDetails() {
        val calls = listOf(
            AgentToolCall("spawn", "spawn_process", """{"command":"npm run dev"}"""),
            AgentToolCall("read", "process_output", """{"process_id":"process-1"}"""),
        )
        val results = calls.map { AgentToolResult(it.id, it.name, "{}") }
        val group = (AgentActivityProjection.conversation(listOf(
            AgentMessage.assistant("", calls), AgentMessage.tools(results)))
            .single() as AgentConversationItem.Activity).group
        val rendered = group.operations.joinToString(" ") { "${it.title} ${it.detail}" }
        assertTrue(rendered.contains("background process"))
        assertTrue(rendered.contains("npm run dev"))
        assertTrue(rendered.contains("process-1"))
        assertFalse(rendered.contains("Project operation"))
    }

}

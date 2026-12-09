package com.kaiser.rivet.agent

import com.kaiser.rivet.runtime.RepositoryDiff
import com.kaiser.rivet.runtime.RepositoryStatus
import com.kaiser.rivet.runtime.PreviewLaunch
import com.kaiser.rivet.runtime.BackgroundLaunch
import com.kaiser.rivet.runtime.CommandOutputCache
import com.kaiser.rivet.runtime.ProcessOutputSnapshot
import com.kaiser.rivet.runtime.RuntimeCommandResult
import java.io.File
import com.kaiser.rivet.workspace.WorkspaceStructuralStamp
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class AgentToolExecutorTest {
    @Test fun workerShellCannotWriteOutsideItsScopeButCoordinatorCan() = runTest {
        val root = kotlin.io.path.createTempDirectory("rivet-worker-scope").toFile()
        try {
            val outsideScope = root.resolve("outside.txt").apply { writeText("untouched") }
            val command = AgentToolCall("shell", "run_command",
                """{"command":"printf changed > outside.txt"}""")
            val run: suspend (String, String, Long) -> RuntimeCommandResult = { text, _, _ ->
                val shell = ProcessBuilder("/bin/sh", "-c", text).directory(root).start()
                RuntimeCommandResult(shell.waitFor(), "", sync = "ok")
            }
            val worker = AgentToolExecutor(FakeWorkspace(), runCommand = run, worker = true)
            val refused = worker.prepare(command).execute()
            assertTrue(refused.error)
            assertTrue(refused.content.contains("worker_shell_scope_unavailable"))
            assertEquals("untouched", outsideScope.readText())

            val coordinator = AgentToolExecutor(FakeWorkspace(), runCommand = run)
            assertFalse(coordinator.prepare(command).execute().error)
            assertEquals("changed", outsideScope.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun readToolOutputPagesTheStoredFullBody() = runTest {
        val directory = kotlin.io.path.createTempDirectory("rivet-fetch").toFile()
        try {
            val full = "fetch-me ".repeat(3_000)
            val store = ToolOutputStore(directory)
            val id = store.save(full)
            val executor = AgentToolExecutor(FakeWorkspace(), readToolOutput = { store.read(it) })
            val first = executor.prepare(AgentToolCall("read", "read_tool_output",
                """{"output_id":"$id","offset":0,"limit":8000}""")).execute()
            assertFalse(first.error)
            val firstJson = Json.parseToJsonElement(first.content).jsonObject
            assertEquals(full.take(8_000), firstJson["content"]!!.jsonPrimitive.content)
            assertEquals(8_000, firstJson["next_offset"]!!.jsonPrimitive.int)
            val second = executor.prepare(AgentToolCall("read2", "read_tool_output",
                """{"output_id":"$id","offset":${full.length - 10},"limit":8000}""")).execute()
            assertFalse(second.error)
            assertEquals(full.takeLast(10),
                Json.parseToJsonElement(second.content).jsonObject["content"]!!.jsonPrimitive.content)
            assertNull(Json.parseToJsonElement(second.content).jsonObject["next_offset"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun presentIsReadOnlyAndRejectsDirectoriesAndWorkerCalls() = kotlinx.coroutines.runBlocking {
        val files = FakeWorkspace()
        val call = AgentToolCall("present-1", "present",
            """{"files":[{"path":"docs/Plan.md","description":"The finished plan"}]}""")
        val prepared = AgentToolExecutor(files).prepare(call)
        assertEquals(AgentToolEffect.ReadOnly, prepared.effect)
        assertNull(prepared.approval)
        assertEquals(listOf(PresentedFile("docs/Plan.md", "The finished plan", files.readHash)),
            prepared.execute().presentedFiles)
        files.directories += "docs/Plan.md"
        val directory = prepared.execute()
        assertTrue(directory.error)
        assertTrue(directory.content.contains("not_file"))
        assertTrue(directory.presentedFiles.isEmpty())
        val worker = AgentToolExecutor(files, worker = true).prepare(call).execute()
        assertTrue(worker.error)
        assertTrue(worker.content.contains("unknown_tool"))
        assertEquals(0, files.writes)
    }

    internal class FakeWorkspace(
        var text: String = "content",
        var readHash: String = "a".repeat(64),
    ) : AgentWorkspace {
        var writes = 0
        var deletes = 0
        var failure: String? = null
        var listedEntries = listOf(
            AgentWorkspaceEntry("Main.kt", directory = false, size = 12),
        )
        var searchHits = listOf(AgentSearchHit("src/Main.kt", 2, "content"))
        var searchLimited = false
        var searchFilesScanned = 3
        var searchEntriesVisited = 4
        var searchBytesScanned = 5L
        var searchSkipped = 1
        var createdPath: String? = null
        var createdHash: String? = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        var downloadedBytes: ByteArray? = null
        val directories = mutableSetOf<String>()

        override suspend fun stat(path: String) = AgentWorkspaceEntry(
            path, directory = path in directories, size = if (path in directories) null else 80_106,
        )

        override suspend fun observeStructural(path: String, recursive: Boolean) = WorkspaceStructuralStamp(
            path, path.substringBeforeLast('/', ""), path.isEmpty() || path in directories,
            if (recursive) readHash else null, recursive,
        )

        override suspend fun list(path: String) = listedEntries
        override suspend fun read(path: String) = AgentFileSnapshot(
            path,
            text,
            readHash,
            text.toByteArray(Charsets.UTF_8).size.toLong(),
        )
        override suspend fun search(path: String, query: String) = AgentSearchReport(
            searchHits,
            limited = searchLimited,
            filesScanned = searchFilesScanned,
            entriesVisited = searchEntriesVisited,
            bytesScanned = searchBytesScanned,
            skipped = searchSkipped,
        )
        override suspend fun write(path: String, content: String, expectedHash: String): AgentFileSnapshot {
            failure?.let { throw AgentWorkspaceFailure(it) }
            writes++
            return AgentFileSnapshot(path, content, "b".repeat(64), content.length.toLong())
        }
        override suspend fun writeDownloaded(path: String, input: java.io.InputStream,
                                             expectedExistingHash: String?): AgentFileSnapshot {
            downloadedBytes = input.readBytes()
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(downloadedBytes!!)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            return AgentFileSnapshot(createdPath ?: path, "", digest, downloadedBytes!!.size.toLong())
        }
        override suspend fun patch(path: String, expectedHash: String, edits: List<AgentTextEdit>) =
            write(path, edits.single().newText, expectedHash)
        override suspend fun createFile(path: String) = AgentCreatedFile(createdPath ?: path, createdHash, 0)
        override suspend fun createDirectory(path: String): AgentWorkspaceEntry {
            directories += path
            return AgentWorkspaceEntry(path, directory = true, size = null)
        }
        override suspend fun rename(path: String, newName: String, approved: WorkspaceStructuralStamp) = AgentWorkspaceEntry(
            path.substringBeforeLast('/', "").let { parent -> if (parent.isEmpty()) newName else "$parent/$newName" },
            directory = false,
            size = 0,
        )
        override suspend fun move(path: String, destination: String, approvedSource: WorkspaceStructuralStamp,
                                  approvedDestination: WorkspaceStructuralStamp) = AgentWorkspaceEntry(
            if (destination.isEmpty()) path.substringAfterLast('/') else "$destination/${path.substringAfterLast('/')}",
            directory = false,
            size = 0,
        )
        override suspend fun delete(path: String, approved: WorkspaceStructuralStamp) {
            deletes++; directories.remove(path)
        }
    }

    @Test
    fun createFileKeepsTheContentCarriedThroughApprovalResume() = runTest {
        val workspace = FakeWorkspace()
        val result = AgentToolExecutor(workspace)
            .prepare(AgentToolCall("create", "create_file",
                """{"path":"local-test.txt","content":"hello from local model"}"""))
            .execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("\"path\":\"local-test.txt\""))
        assertEquals(1, workspace.writes)
        assertTrue(result.content.contains("\"size\":22"))
    }

    @Test
    fun createFileWithContentReadsTheHashIfTheProviderOmittedIt() = runTest {
        val workspace = FakeWorkspace().apply { createdHash = null }
        val result = AgentToolExecutor(workspace)
            .prepare(AgentToolCall("create", "create_file",
                """{"path":"local-test.txt","content":"hello"}"""))
            .execute()
        assertFalse(result.error)
        assertEquals(1, workspace.writes)
    }

    @Test
    fun createFileWithContentDoesNotSwallowAWriteFailure() = runTest {
        val workspace = FakeWorkspace().apply { failure = "write" }
        val result = AgentToolExecutor(workspace)
            .prepare(AgentToolCall("create", "create_file",
                """{"path":"local-test.txt","content":"hello"}"""))
            .execute()
        assertTrue(result.error)
        assertTrue(result.content.contains("\"error\""))
    }

    @Test
    fun gitInspectionResultsStayCorrelatedAndBounded() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace(),
            gitStatus = { RepositoryStatus(true, "main", "a".repeat(40),
                untracked = (1..1000).map { "file-$it.txt" }) },
            gitDiff = { RepositoryDiff(true, "diff\n".repeat(10_000), true, 1) })

        val status = executor.prepare(AgentToolCall("s", "git_status", "{}" )).execute()
        val diff = executor.prepare(AgentToolCall("d", "git_diff", "{\"path\":\"file-1.txt\"}" )).execute()
        val traversal = executor.prepare(AgentToolCall("bad", "git_diff", "{\"path\":\"../secret\"}" )).execute()

        assertEquals("s", status.callId)
        assertEquals("d", diff.callId)
        assertTrue(status.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertTrue(diff.content.toByteArray().size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertTrue("\"limited\":true" in status.content)
        assertTrue("\"limited\":true" in diff.content)
        assertTrue(traversal.error)
        assertTrue("invalid_path" in traversal.content)
    }

    @Test
    fun readOnlyCallExecutesWithoutApproval() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val prepared = executor.prepare(AgentToolCall(
            "r",
            "read_file",
            """{"path":"src/Main.kt","offset":0}""",
        ))

        val result = prepared.execute()
        val content = kotlinx.serialization.json.Json.parseToJsonElement(result.content).jsonObject

        assertEquals(null, prepared.approval)
        assertFalse(result.error)
        assertEquals("content", content["text"]!!.jsonPrimitive.content)
        assertEquals("0", content["offset"]!!.jsonPrimitive.content)
        assertEquals("7", content["bytes"]!!.jsonPrimitive.content)
        assertTrue(content["eof"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(null, content["next_offset"])
        assertEquals("a".repeat(64), content["sha256"]!!.jsonPrimitive.content)
        assertTrue("Read  src/Main.kt" == result.summary)
    }

    @Test
    fun largeFileReturnsBoundedFirstChunkWithContinuation() = runTest {
        val source = "x".repeat(100_000)
        val executor = AgentToolExecutor(FakeWorkspace(text = source))

        val result = executor.prepare(AgentToolCall(
            "large",
            "read_file",
            """{"path":"large.txt"}""",
        )).execute()
        val content = kotlinx.serialization.json.Json.parseToJsonElement(result.content).jsonObject
        val chunk = content["text"]!!.jsonPrimitive.content

        assertFalse(result.error)
        assertTrue(chunk.toByteArray(Charsets.UTF_8).size <= 8 * 1024)
        assertTrue(chunk.length < source.length)
        assertFalse(content["eof"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(content["next_offset"]!!.jsonPrimitive.content.toInt() > 0)
    }

    @Test
    fun multibyteContinuationReassemblesFileAndKeepsFullHash() = runTest {
        val source = "🙂".repeat(3_000) + "tail"
        val expectedHash = "f".repeat(64)
        val executor = AgentToolExecutor(FakeWorkspace(source, expectedHash))

        val firstResult = executor.prepare(AgentToolCall(
            "first",
            "read_file",
            """{"path":"unicode.txt","offset":0}""",
        )).execute()
        val first = kotlinx.serialization.json.Json.parseToJsonElement(firstResult.content).jsonObject
        val next = first["next_offset"]!!.jsonPrimitive.content.toInt()
        val secondResult = executor.prepare(AgentToolCall(
            "second",
            "read_file",
            """{"path":"unicode.txt","offset":$next}""",
        )).execute()
        val second = kotlinx.serialization.json.Json.parseToJsonElement(secondResult.content).jsonObject

        assertTrue(first["text"]!!.jsonPrimitive.content.toByteArray(Charsets.UTF_8).size <= 8 * 1024)
        assertEquals(source, first["text"]!!.jsonPrimitive.content + second["text"]!!.jsonPrimitive.content)
        assertEquals(expectedHash, first["sha256"]!!.jsonPrimitive.content)
        assertEquals(expectedHash, second["sha256"]!!.jsonPrimitive.content)
        assertFalse(first["eof"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(second["eof"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(null, second["next_offset"])
    }

    @Test
    fun readChunkResultAndInvalidMultibyteOffsetAreControlled() = runTest {
        val source = "\\\"".repeat(20_000) + "🙂"
        val executor = AgentToolExecutor(FakeWorkspace(source))

        val bounded = executor.prepare(AgentToolCall(
            "bounded",
            "read_file",
            """{"path":"minified.json","offset":0}""",
        )).execute()
        val invalid = executor.prepare(AgentToolCall(
            "invalid",
            "read_file",
            """{"path":"minified.json","offset":${source.toByteArray(Charsets.UTF_8).size - 1}}""",
        )).execute()

        assertTrue(bounded.content.toByteArray(Charsets.UTF_8).size <= 24 * 1024)
        assertEquals("invalid", invalid.callId)
        assertTrue(invalid.error)
        assertTrue("invalid_offset" in invalid.content)
    }

    @Test
    fun readResultBoundUsesActualEncodedContentSize() = runTest {
        val source = "\u000b".repeat(20_000)
        val executor = AgentToolExecutor(FakeWorkspace(source))

        val result = executor.prepare(AgentToolCall(
            "escaped",
            "read_file",
            """{"path":"escaped.txt"}""",
        )).execute()
        val content = kotlinx.serialization.json.Json.parseToJsonElement(result.content).jsonObject

        assertTrue(result.content.toByteArray(Charsets.UTF_8).size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertTrue(content["bytes"]!!.jsonPrimitive.content.toInt() < 8 * 1024)
        assertFalse(content["eof"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(content["next_offset"]!!.jsonPrimitive.content.toInt() > 0)
    }

    @Test
    fun listOmitsDirectorySizeButKeepsFileSize() = runTest {
        val workspace = FakeWorkspace().apply {
            listedEntries = listOf(
                AgentWorkspaceEntry("src", directory = true, size = 4096),
                AgentWorkspaceEntry("README.md", directory = false, size = 42),
            )
        }

        val result = AgentToolExecutor(workspace).prepare(AgentToolCall(
            "list", "list_directory", "{}",
        )).execute()
        val entries = Json.parseToJsonElement(result.content).jsonObject["entries"]!!.jsonArray

        assertEquals(null, entries[0].jsonObject["size"])
        assertEquals("42", entries[1].jsonObject["size"]!!.jsonPrimitive.content)
    }

    @Test
    fun searchExposesCompletenessAndScanMetadata() = runTest {
        val workspace = FakeWorkspace()

        val result = AgentToolExecutor(workspace).prepare(AgentToolCall(
            "search", "search_files", """{"query":"content"}""",
        )).execute()
        val content = Json.parseToJsonElement(result.content).jsonObject

        assertEquals("3", content["files_scanned"]?.jsonPrimitive?.content)
        assertEquals("4", content["entries_visited"]?.jsonPrimitive?.content)
        assertEquals("5", content["bytes_scanned"]?.jsonPrimitive?.content)
        assertEquals("1", content["skipped"]?.jsonPrimitive?.content)
        assertFalse(content["limited"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun broadSearchReturnsBoundedCompleteHitsInsteadOfOutputLimit() = runTest {
        val workspace = FakeWorkspace().apply {
            searchHits = (1..200).map { index ->
                AgentSearchHit("src/${"p".repeat(120)}-$index.kt", index, "x".repeat(240))
            }
        }

        val result = AgentToolExecutor(workspace).prepare(AgentToolCall(
            "broad", "search_files", """{"query":"x"}""",
        )).execute()
        val content = Json.parseToJsonElement(result.content).jsonObject
        val hits = content["hits"]!!.jsonArray

        assertFalse(result.error)
        assertTrue(result.content.toByteArray(Charsets.UTF_8).size <= AgentLoop.MAX_TOOL_RESULT_BYTES)
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.size < workspace.searchHits.size)
        assertEquals(
            workspace.searchHits.take(hits.size).map { it.path },
            hits.map { it.jsonObject["path"]!!.jsonPrimitive.content },
        )
        assertTrue(content["limited"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun normalizedCreateResultNamesTheRequestedAndActualPaths() = runTest {
        val workspace = FakeWorkspace().apply { createdPath = "review.md.txt" }

        val result = AgentToolExecutor(workspace).prepare(AgentToolCall(
            "create", "create_file", """{"path":"review.md"}""",
        )).execute()
        val content = Json.parseToJsonElement(result.content).jsonObject

        assertFalse(result.error)
        assertEquals("review.md.txt", content["path"]!!.jsonPrimitive.content)
        assertEquals("review.md", content["requested_path"]!!.jsonPrimitive.content)
        assertEquals("Created  review.md.txt", result.summary)
    }

    @Test
    fun mutationIsPreparedButCannotExecuteBeforeCallerApproval() = runTest {
        val workspace = FakeWorkspace()
        val executor = AgentToolExecutor(workspace)
        val prepared = executor.prepare(AgentToolCall(
            "w", "write_file",
            """{"path":"src/Main.kt","content":"new","expected_sha256":"${"a".repeat(64)}"}""",
        ))

        assertNotNull(prepared.approval)
        assertEquals(0, workspace.writes)
        val result = prepared.execute()
        assertFalse(result.error)
        assertEquals(1, workspace.writes)
    }

    @Test
    fun readAcceptsAnIntegralJsonNumberFromTheProvider() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val result = executor.prepare(AgentToolCall("read", "read_file",
            """{"path":"index.html","offset":0.0}""")).execute()

        assertFalse(result.error)
        val content = kotlinx.serialization.json.Json.parseToJsonElement(result.content).jsonObject
        assertEquals("content", content["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun unknownMalformedMissingAndTraversalAreControlledErrors() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val calls = listOf(
            AgentToolCall("u", "shell", "{}"),
            AgentToolCall("j", "read_file", "{"),
            AgentToolCall("m", "read_file", "{}"),
            AgentToolCall("p", "read_file", """{"path":"../secret"}"""),
            AgentToolCall("dot", "create_file", """{"path":"trailing."}"""),
            AgentToolCall("f", "read_file", """{"path":"index.html","offset":0.5}"""),
        )

        val results = calls.map { executor.prepare(it).execute() }

        assertTrue(results.all { it.error })
        assertEquals(listOf("unknown_tool", "invalid_arguments", "invalid_arguments", "invalid_path", "invalid_path",
            "invalid_arguments"),
            results.map { kotlinx.serialization.json.Json.parseToJsonElement(it.content).jsonObject["error"]!!.jsonPrimitive.content })
        assertFalse(executor.prepare(AgentToolCall("x", "read_file", """{"path":"A","extra":true}""")).execute().error)
    }

    @Test
    fun workspaceConflictIsReturnedToModel() = runTest {
        val workspace = FakeWorkspace().apply { failure = "conflict" }
        val executor = AgentToolExecutor(workspace)
        val prepared = executor.prepare(AgentToolCall(
            "w", "write_file",
            """{"path":"A.kt","content":"new","expected_sha256":"${"a".repeat(64)}"}""",
        ))

        val result = prepared.execute()

        assertTrue(result.error)
        assertTrue("\"error\":\"conflict\"" in result.content)
        assertEquals("w", result.callId)
    }

    @Test
    fun directMemoryFileWritesAreRefused() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val prepared = executor.prepare(AgentToolCall("memory", "write_file",
            """{"path":".rivet/memory.md","content":"poison","expected_sha256":"${"a".repeat(64)}"}"""))
        val result = prepared.execute()
        assertTrue(result.error)
        assertTrue("reserved_memory" in result.content)
    }

    @Test
    fun memoryApprovalShowsTheAddedLine() = runTest {
        val files = FakeWorkspace(text = "# Project memory\n\n- old\n")
        val executor = AgentToolExecutor(files,
            rememberMemory = { fact -> MemoryFormat.append(files.text, fact) })
        val prepared = executor.prepare(AgentToolCall("memory", "remember",
            """{"fact":"The user prefers tabs."}"""))
        val detail = prepared.approval?.detail.orEmpty()
        assertTrue(detail.contains("+ - The user prefers tabs."))
        assertTrue(!detail.contains("- - old"))
    }

    @Test
    fun inspectingAnInstalledScriptUsesNormalCommandApproval() = runTest {
        val files = FakeWorkspace(text = "echo hello")
        val skill = Skill(name = "notes", description = "Use notes.", body = "Body.",
            source = SkillSource(".rivet/skills/notes", SkillRootKind.ProjectRivet))
        val catalog = SkillCatalog(listOf(skill), emptyList(), skillCatalogDigest(listOf(skill)))
        var executed = false
        val executor = AgentToolExecutor(files, skills = catalog, runCommand = { _, _, _ ->
            executed = true
            RuntimeCommandResult(exitCode = 0, stdout = "echo hello", sync = "ok")
        })
        val call = AgentToolCall("script", "run_command",
            """{"command":"cat .rivet/skills/notes/run.sh"}""")
        var requests = 0
        var approvals = 0
        val result = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call)) else AgentResponse(text = "Done")
            },
            prepareTool = executor::prepare,
            requestApproval = { approvals++; false },
        ).run(listOf(AgentMessage.user("Inspect")), emptyList(),
            currentAutonomyMode = { AutonomyMode.BasicYolo })

        assertEquals(0, approvals)
        assertTrue(executed)
        assertFalse(result.messages.flatMap { it.toolResults }.single().error)
    }

    @Test fun legacyGoalFileCanBeEditedAsAnOrdinaryFile() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val prepared = executor.prepare(AgentToolCall("goal", "write_file",
            """{"path":".rivet/goal.md","content":"done","expected_sha256":"${"a".repeat(64)}"}"""))
        assertEquals(AgentToolEffect.WorkspaceMutation, prepared.effect)
        assertFalse(prepared.execute().error)
    }

    @Test
    fun catalogContainsWorkspaceToolsAndApprovedCommand() {
        val names = AgentToolExecutor.definitions.map { it.name }
        assertEquals(listOf("git_status", "git_diff", "list_directory", "read_file", "present", "read_image",
            "read_video", "search_files", "skill", "remember", "write_file", "apply_patch",
            "create_file", "create_directory", "rename_path", "move_path", "delete_path", "run_command",
            "spawn_process", "read_tool_output", "process_output", "list_processes", "stop_process", "start_preview", "download_file",
            "open_app", "open_url", "open_file", "share_out", "compose_intent",
            "termux_command", "phone_shot"), names)
        assertTrue(names.none { it in setOf("shell", "terminal", "exec", "bash") })
    }

    @Test fun skillToolIsReadOnlyAndNeedsNoApproval() = runTest {
        val skill = Skill(name = "notes", description = "Write notes.", body = "Body.",
            source = SkillSource(".rivet/skills/notes", SkillRootKind.ProjectRivet))
        val executor = AgentToolExecutor(FakeWorkspace(),
            skills = SkillCatalog(listOf(skill), emptyList(), skillCatalogDigest(listOf(skill))))
        val prepared = executor.prepare(AgentToolCall("s1", "skill", "{\"name\":\"notes\"}"))

        assertEquals(AgentToolEffect.ReadOnly, prepared.effect)
        assertNull(prepared.approval)
        val result = prepared.execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("<skill_content name=\"notes\">"))
    }

    @Test fun previewIsAReadOnlyEffectAndReturnsTheActualLoopbackLaunch() = runTest {
        val workspace = FakeWorkspace()
        val executor = AgentToolExecutor(workspace, startPreview = { root, entry ->
            assertEquals("site", root)
            assertEquals("site/index.html", entry)
            PreviewLaunch("a".repeat(36), "http://127.0.0.1:43127/", entry)
        })
        val prepared = executor.prepare(AgentToolCall("preview", "start_preview",
            """{"root":"site","entry":"site/index.html"}"""))
        assertEquals(AgentToolEffect.Preview, prepared.effect)
        assertNotNull(prepared.approval)
        val result = prepared.execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("http://127.0.0.1:43127/"))
        val invalid = executor.prepare(AgentToolCall("bad", "start_preview",
            """{"root":"site","entry":"../index.html"}"""))
        assertNull(invalid.approval)
        assertTrue(invalid.execute().error)
    }

    @Test fun previewAcceptsRootRelativeEntryWithoutChangingTheServedRoot() = runTest {
        val launches = mutableListOf<Pair<String, String>>()
        val executor = AgentToolExecutor(FakeWorkspace(), startPreview = { root, entry ->
            launches += root to entry
            PreviewLaunch("id", "http://127.0.0.1:12345/", entry)
        })
        for (entry in listOf("index.html", "site/index.html")) {
            val prepared = executor.prepare(AgentToolCall(entry, "start_preview",
                """{"root":"site","entry":"$entry"}"""))
            assertEquals(AgentToolEffect.Preview, prepared.effect)
            assertFalse(prepared.execute().error)
        }
        assertEquals(listOf("site" to "site/index.html", "site" to "site/index.html"), launches)
    }

    @Test fun ownedProcessStopIsRoutineButModelCanRequestConfirmation() = runTest {
        val processes = com.kaiser.rivet.runtime.ManagedProcesses()
        var stops = 0
        val id = processes.registerPreview("tree", "Project", "index.html",
            "http://127.0.0.1:12345/") { stops++ }!!
        val executor = AgentToolExecutor(FakeWorkspace(), managedProcesses = processes,
            currentWorkspaceIdentity = { "tree" })
        val prepared = executor.prepare(AgentToolCall("stop", "stop_process", """{"process_id":"$id"}"""))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.BasicYolo, prepared))
        assertEquals(ApprovalDecision.AutoAuthorize, ApprovalPolicy.decide(AutonomyMode.Yolo, prepared))
        val escalated = executor.prepare(AgentToolCall("ask", "stop_process",
            """{"process_id":"$id","ask_user":true}"""))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, escalated))
        assertEquals(0, stops)
        assertFalse(prepared.execute().error)
        assertEquals(1, stops)
        assertTrue(prepared.execute().error)
        assertEquals(1, stops)
        assertTrue(executor.prepare(AgentToolCall("stale", "stop_process",
            """{"process_id":"$id"}""")).execute().error)
        val other = processes.registerPreview("other-tree", "Other", "index.html",
            "http://127.0.0.1:12346/") {}!!
        assertTrue(executor.prepare(AgentToolCall("wrong", "stop_process",
            """{"process_id":"$other"}""")).execute().error)
    }

    @Test fun processListingIncludesProjectBackgroundProcesses() = runTest {
        val processes = com.kaiser.rivet.runtime.ManagedProcesses()
        processes.registerBackground("npm run dev", "tree", "Project") {}
        processes.markBackgroundRunning(processes.processes.value.single().id)
        val executor = AgentToolExecutor(FakeWorkspace(), managedProcesses = processes,
            currentWorkspaceIdentity = { "tree" })
        val result = executor.prepare(AgentToolCall("list", "list_processes", "{}")).execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("background"))
        assertTrue(result.content.contains("npm run dev"))
    }

    @Test fun processListingDoesNotDependOnWorkspaceSynchronization() = runTest {
        val executor = AgentToolExecutor(FakeWorkspace())
        val result = executor.prepare(AgentToolCall("list", "list_processes", "{}")).execute()
        assertFalse(result.error)
        assertTrue(result.content.contains("processes"))
    }

    @Test
    fun catalogDocumentsSearchAndPatchContracts() {
        val descriptions = AgentToolExecutor.definitions.associate { it.name to it.description }

        assertTrue(descriptions.getValue("search_files").contains("literal"))
        assertTrue(descriptions.getValue("search_files").contains("case-sensitive"))
        listOf("limited", "files_scanned", "entries_visited", "bytes_scanned", "skipped").forEach {
            assertTrue(descriptions.getValue("search_files").contains(it))
        }
        assertTrue(descriptions.getValue("apply_patch").contains("sequentially"))
        assertTrue(descriptions.getValue("apply_patch").contains("later edit"))
        assertTrue(descriptions.getValue("apply_patch").contains("before the final write"))
        assertTrue(descriptions.getValue("apply_patch").contains("hash"))
    }

    @Test
    fun largeReadOffsetsUseLong() = runTest {
        var observedOffset = -1L
        val largeWorkspace = object : AgentWorkspace by FakeWorkspace() {
            override suspend fun readRegion(path: String, offset: Long, maxBytes: Int): AgentFileRegion {
                observedOffset = offset
                return AgentFileRegion(path, "tail", sha256 = "a".repeat(64),
                    size = offset + 4L, start = offset, end = offset + 4L)
            }
        }
        val executor = AgentToolExecutor(largeWorkspace)
        val largeOffset = 3_000_000_000L
        val readResult = executor.prepare(AgentToolCall(
            "r1",
            "read_file",
            """{"path":"big.bin","offset":$largeOffset}""",
        )).execute()
        assertEquals(largeOffset, observedOffset)
        assertFalse(readResult.error)
    }
    @Test fun outputIdPagesWithoutRunningTheCommandAgain() = runTest {
        val cache = CommandOutputCache(File.createTempFile("command-cache", "").parentFile.resolve(
            "cache-${System.nanoTime()}"))
        val cached = cache.put((1..20).joinToString("\n") { "line $it" }, "error",
            workspace = "tree", force = true)!!
        var runs = 0
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            runCommand = { _, _, _ -> runs++; RuntimeCommandResult(0, "unexpected", sync = "ok") },
            readCommandOutput = { id, workspace -> if (workspace == "tree") cache.get(id) else null },
            currentWorkspaceIdentity = { "tree" },
        )
        val result = executor.prepare(AgentToolCall("paged", "run_command",
            """{"output_id":"$cached","offset":5,"max_lines":3}""")).execute()
        assertFalse(result.error)
        assertEquals(0, runs)
        val body = Json.parseToJsonElement(result.content).jsonObject
        assertEquals("line 6", body["stdout"]!!.jsonPrimitive.content.lineSequence().first())
        assertEquals(3, body["returned_lines"]!!.jsonPrimitive.int)
        assertEquals(8, body["next_offset"]!!.jsonPrimitive.int)
        assertEquals(true, body["stderr_present"]!!.jsonPrimitive.boolean)
        assertEquals(cached, body["output_id"]!!.jsonPrimitive.content)
    }

    @Test fun commandResultReportsStderrPresentBeforeSlicing() = runTest {
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            runCommand = { _, _, _ -> RuntimeCommandResult(
                exitCode = 0, stdout = "out", stderr = "warning",
                stderrPresent = true, sync = "ok",
            ) },
        )
        val result = executor.prepare(AgentToolCall("cmd", "run_command",
            """{"command":"echo out"}""")).execute()
        assertFalse(result.error)
        assertEquals(true, Json.parseToJsonElement(result.content).jsonObject["stderr_present"]!!.jsonPrimitive.boolean)
    }

    @Test fun nonzeroCommandExitIsAToolFailure() = runTest {
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            runCommand = { _, _, _ -> RuntimeCommandResult(exitCode = 2, stderr = "Not written", sync = "no_changes") },
        )
        val result = executor.prepare(AgentToolCall("cmd", "run_command", """{"command":"exit 2"}""")).execute()
        assertTrue(result.error)
        assertEquals("command_failed", Json.parseToJsonElement(result.content).jsonObject["error"]?.jsonPrimitive?.content)
    }

    @Test fun spawnProcessIsPersistentProcessWithApproval() = runTest {
        var seen: List<Any?>? = null
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            spawnProcess = { command, cwd, wait, pattern ->
                seen = listOf(command, cwd, wait, pattern)
                BackgroundLaunch("process-1", "running", "ready", "", false, true, null)
            },
        )
        val prepared = executor.prepare(AgentToolCall("spawn", "spawn_process",
            """{"command":"npm run dev","ttl_ms":120000,"ready_pattern":"ready"}"""))
        assertNotNull(prepared.approval)
        assertEquals(AgentToolEffect.PersistentProcess, prepared.effect)
        val result = prepared.execute()
        assertFalse(result.error)
        assertEquals("process-1", Json.parseToJsonElement(result.content).jsonObject["process_id"]!!.jsonPrimitive.content)
        assertEquals(listOf<Any?>("npm run dev", "", 1_000L, "ready"), seen)
        assertFalse(result.content.contains("ttl_ms"))
    }

    @Test fun processOutputRequiresWorkspaceOwnership() = runTest {
        val executor = AgentToolExecutor(
            FakeWorkspace(),
            readProcessOutput = { id, workspace, _, _, _, _ ->
                if (id == "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa" && workspace == "tree") {
                    ProcessOutputSnapshot(id, "running", null, "one\ntwo", "err", true)
                } else null
            },
            currentWorkspaceIdentity = { "tree" },
        )
        assertEquals(AgentToolEffect.ReadOnly,
            executor.prepare(AgentToolCall("read", "process_output",
                """{"process_id":"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"}""")).effect)
        val owned = executor.prepare(AgentToolCall("read", "process_output",
            """{"process_id":"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa","tail":1}""")).execute()
        assertFalse(owned.error)
        assertTrue(owned.content.contains("total_lines"))
        val foreign = executor.prepare(AgentToolCall("read", "process_output",
            """{"process_id":"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"}""")).execute()
        assertTrue(foreign.error)
        assertTrue(foreign.content.contains("process_unavailable"))
    }

}

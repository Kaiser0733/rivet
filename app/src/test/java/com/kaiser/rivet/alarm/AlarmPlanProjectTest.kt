package com.kaiser.rivet.alarm

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.ComposerProjectScope
import com.kaiser.rivet.browser.BrowserRuntime
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.browser.ReaderService
import com.kaiser.rivet.browser.WakeReader
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.SessionRunRegistry
import com.kaiser.rivet.chat.StoredProviderRuntimeSource
import com.kaiser.rivet.provider.CHATGPT_REQUIRED_SCOPE
import com.kaiser.rivet.provider.ChatGptBundle
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.http
import com.kaiser.rivet.provider.providerClient
import com.kaiser.rivet.runtime.CommandOutput
import com.kaiser.rivet.runtime.CommandProcess
import com.kaiser.rivet.runtime.RuntimeController
import com.kaiser.rivet.storage.AutonomyStore
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.storage.diagnostics
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlarmPlanProjectTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val plan = ProviderConfig("synthetic", ProviderType.ChatGptPlan, "Test",
        "https://api.openai.com/v1", "gpt-6.3-astra", ReasoningLevel.Low)
    private val grant = ChatGptBundle("client-test", "fixture-only", "no-refresh", "unused", 3600,
        System.currentTimeMillis(), listOf("openid", CHATGPT_REQUIRED_SCOPE), "account-1", null)
    private val secrets by lazy { SecretStore(app, SecretKeySpec(ByteArray(32), "AES")) }
    private val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val host = MockWebServer()
    private val original = http.interceptors
    private val publicGets = mutableListOf<String>()
    private val reader by lazy {
        ReaderService::class.java.getDeclaredField("client").apply { isAccessible = true }
            .get(WakeReader.service) as OkHttpClient
    }
    private val originalReader by lazy { reader.interceptors }
    private val interceptors = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }

    @Before fun setUp() {
        host.start(InetAddress.getByName("127.0.0.1"), 0)
        val loopback = "http://127.0.0.1:" + host.port + "/v1/responses"
        val local = Interceptor { chain ->
            val post = chain.request()
            check(post.method == "POST" && post.url.toString() in setOf(
                "https://api.openai.com/v1/responses", "https://api.river.ai/v1/chat/completions"))
            check(post.header("Authorization") == "Bearer fixture-only")
            chain.proceed(post.newBuilder().url(loopback).removeHeader("Authorization").build())
        }
        interceptors.set(http, listOf(local) + original)
        check(http.interceptors.first() === local)
        val public = Interceptor { chain ->
            val request = chain.request()
            // Fragments never travel on the wire; normalize the intercepted URL before comparing.
            val target = request.url.newBuilder().fragment(null).build().toString()
            check(request.method == "GET" && target == "https://example.org/research")
            check(request.header("Cookie") == null && request.header("Authorization") == null)
            publicGets += target
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).request(request).message("Test")
                .body("PUBLIC_FIXTURE_621".toResponseBody("text/plain".toMediaType())).build()
        }
        interceptors.set(reader, listOf(public) + originalReader)
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After fun cleanUp() = runBlocking<Unit> {
        interceptors.set(http, original)
        interceptors.set(reader, originalReader)
        disk.coroutineContext[Job]?.cancelAndJoin()
        Dispatchers.resetMain()
        host.shutdown()
    }

    private fun register(bundle: ChatGptBundle) = check(secrets.saveOAuthBundle(plan.id,
        Json.encodeToString(ChatGptBundle.serializer(), bundle)))

    private fun response(item: String) {
        val done = """{"type":"response.completed","response":{"usage":{"input_tokens":80,"output_tokens":6}}}"""
        host.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: $item\n\ndata: $done\n\n"))
    }

    @Test fun riverModelSeesOnlyCurrentProjectAfterAnOutAndBackMove() = river(moved = true)
    @Test fun riverModelCanSetListAndCancelWithoutAChatPanel() = river(moved = false)
    @Test fun blankWakeOnTheWireResumesWithoutRunningTheProjectCommandAgain() = basicMode {
        river(moved = false, blankAfterCommand = true)
    }

    private fun river(moved: Boolean, blankAfterCommand: Boolean = false) = runBlocking<Unit> {
        val config = ProviderConfig("river", ProviderType.OpenAiCompatible, "River",
            "https://api.river.ai/v1", "deepseek-ai/DeepSeek-V4.1-Flash")
        val source = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture-only") }
        val authority = "com.kaiser.rivet.alarm.river"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val other = DocumentsContract.buildTreeDocumentUri(authority, "other").toString()
        Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        })
        WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val registry = SessionRunRegistry(app)
        val db = registry.sessions
        val id = checkNotNull(db.create(tree.toString()).id)
        db.rename(id, "QA-1")
        db.setModelSelection(id, SessionModelSelection(config.id, config.model))
        if (moved) {
            val old = listOf(AgentMessage.user("Old project").copy(
                composerWorkspaceId = tree.toString(), composerProjectScope = ComposerProjectScope.BoundProject))
            db.save(old, false, id)
            db.setWorkspace(id, other)
            db.save(old + AgentMessage.user("FOREIGN_77").copy(composerWorkspaceId = other,
                composerProjectScope = ComposerProjectScope.BoundProject) + AgentMessage.assistant("HIDDEN_77"), false, id)
            db.setWorkspace(id, tree.toString())
            assertTrue(db.hasMovedHistory(id))
        }
        fun post() = Json.parseToJsonElement(checkNotNull(host.takeRequest(5, TimeUnit.SECONDS)) {
            "Coordinator made no request"
        }.body.readUtf8()).jsonObject.also {
            assertEquals(config.model, it.getValue("model").jsonPrimitive.content)
            assertFalse("Foreign project reached the wire", "FOREIGN_77" in it.toString() || "HIDDEN_77" in it.toString())
        }
        fun tools(body: JsonObject) = body.getValue("tools").jsonArray.map {
            it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
        }
        fun answer(text: String) {
            val delta = """{"choices":[{"delta":{"content":"$text"},"finish_reason":"stop"}]}"""
            host.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: $delta\n\ndata: [DONE]\n\n"))
        }
        fun tool(name: String, args: String) {
            val call = """{"index":0,"id":"call-$name","type":"function","function":{"name":"$name","arguments":${JsonPrimitive(args)}}}"""
            val delta = """{"choices":[{"delta":{"tool_calls":[$call]},"finish_reason":"tool_calls"}]}"""
            host.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: $delta\n\ndata: [DONE]\n\n"))
        }
        val ui = ChatViewModel(app, db, source, ::providerClient, runRegistry = registry)
        val alarms = AlarmStore(app, db)
        val definitions = setOf("set_alarm", "list_alarms", "cancel_alarm")
        suspend fun waitReply(value: String) {
            val state = ui.uiState.first { it.pendingApproval != null || it.error != null || !it.streaming && it.messages.lastOrNull()?.text == value }
            assertNull(state.pendingApproval)
            assertNull(state.error)
            registry.activeRuns.first { it.isEmpty() }
        }
        try {
            withTimeout(25_000) {
                ui.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
                answer("Ready")
                assertTrue(ui.send("Inspect this project."))
                waitReply("Ready")
                val before = post()
                assertTrue(tools(before).containsAll(definitions))
                tool("set_alarm", """{"time":"10hr","message":"Check the notebook"}""")
                answer("Waiting")
                assertTrue(ui.send("Use set_alarm for 10hr."))
                val allowed = tools(post())
                assertTrue("Missing set_alarm on the River wire: $allowed", "set_alarm" in allowed)
                assertTrue("Missing list/cancel tools: $allowed", allowed.containsAll(definitions))
                assertEquals(tools(before), allowed)
                waitReply("Waiting")
                post()
                val armed = checkNotNull(alarms.read(id)?.pending)
                if (blankAfterCommand) {
                    val launches = mutableListOf<String>()
                    observeCommands(ui, launches)
                    val ticket = armed.makeDue(db)
                    tool("run_command", """{"command":"pwd"}""")
                    answer("")
                    assertFalse(runAlarm(app, ticket.id, ticket.jobId, registry, { true }) {
                        ChatViewModel(app, db, source, ::providerClient, runRegistry = registry, alarmRunner = true)
                            .also { observeCommands(it, launches) }
                    })
                    assertEquals(1, launches.size)
                    assertTrue("run_command" in tools(post()))
                    assertTrue("command-ok" in post().toString())
                    assertEquals(5, host.requestCount)
                    val stopped = ui.uiState.value
                    assertEquals("ResumeAlarm", stopped.errorAction?.name)
                    assertEquals("The model stopped after using tools without a final reply.", stopped.error)
                    answer("The command finished.")
                    ui.retryVisibleFailure(stopped)
                    ui.retryVisibleFailure(stopped)
                    ui.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "The command finished." }
                    registry.activeRuns.first { it.isEmpty() }
                    val results = post().getValue("messages").jsonArray.map { it.jsonObject }
                        .filter { it["tool_call_id"]?.jsonPrimitive?.content == "call-run_command" }
                    assertTrue("command-ok" in results.single().toString())
                    assertEquals(1, launches.size)
                    assertEquals(6, host.requestCount)
                    assertEquals(AlarmPhase.Completed, alarms.read(id)?.phase)
                    return@withTimeout
                }
                if (!moved) {
                    tool("list_alarms", "{}")
                    answer("Listed")
                    assertTrue(ui.send("List my alarms."))
                    waitReply("Listed")
                    post()
                    assertTrue(armed.id in post().toString())
                    tool("cancel_alarm", """{"id":"${armed.id}"}""")
                    answer("Canceled")
                    assertTrue(ui.send("Cancel it."))
                    waitReply("Canceled")
                    post()
                    post()
                    assertEquals(AlarmPhase.Cancelled, alarms.read(id)?.phase)
                } else {
                    val ticket = armed.makeDue(db)
                    val cold = SessionRunRegistry(app)
                    try {
                        answer("Awake")
                        repeat(2) {
                            assertFalse(runAlarm(app, ticket.id, ticket.jobId, cold, { true }) {
                                ChatViewModel(app, cold.sessions, source, ::providerClient, runRegistry = cold, alarmRunner = true)
                            })
                        }
                        assertEquals(AlarmPhase.Completed, alarms.read(id)?.phase)
                        val wake = post()
                        assertTrue(tools(wake).containsAll(definitions))
                        val normalTools = Json.encodeToString(JsonElement.serializer(), before.getValue("tools"))
                            .encodeToByteArray()
                        val wakeTools = Json.encodeToString(JsonElement.serializer(), wake.getValue("tools"))
                            .encodeToByteArray()
                        assertArrayEquals("wake tools must equal the normal turn's tools byte for byte",
                            normalTools, wakeTools)
                        println("HB_MOVED_WAKE_TOOLS_BYTES=${wakeTools.size}")
                        assertTrue("Check the notebook" in wake.toString())
                        assertTrue("HIDDEN_77" in cold.sessions.load(id).messages.toString())
                    } finally {
                        cold.scope.coroutineContext[Job]?.cancelAndJoin()
                    }
                }
                ui.disableModelAlarm(id)
                assertNull(alarms.read(id))
                if (!moved) {
                    answer("Checked")
                    assertTrue(ui.send("Check again."))
                    waitReply("Checked")
                    assertEquals(before["tools"], post()["tools"])
                }
                assertEquals(if (moved) 4 else 8, host.requestCount)
            }
        } finally {
            ui.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            registry.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    private enum class Scenario { Read, Shell, RoutineShell, Expired, WrongAccount, NoScope, LostGrant }

    @Test fun wakeReadsNewNotebookContentsOnlyFromTheGrantedProject() = checkWake(Scenario.Read)
    @Test fun coldShellCanInspectTheProjectButDoesNotSilentlyApproveCommands() = checkWake(Scenario.Shell)
    @Test fun coldBasicModeReadsPublicTextAndRunsTheBoundProjectCommandOnce() = basicMode {
        checkWake(Scenario.RoutineShell)
    }

    private fun basicMode(run: () -> Unit) {
        val settings = AutonomyStore(app)
        val previous = runBlocking { settings.mode.first() }
        try {
            runBlocking { settings.setMode(AutonomyMode.BasicYolo) }
            run()
        } finally {
            runBlocking { settings.setMode(previous) }
        }
    }

    @Test fun expiredAccessDoesNotRefreshOrSend() = checkWake(Scenario.Expired)
    @Test fun aDifferentAccountCannotTakeOverTheWake() = checkWake(Scenario.WrongAccount)
    @Test fun withdrawnPlanScopeCannotBeReplacedWithAnApiKey() = checkWake(Scenario.NoScope)
    @Test fun lostProjectPermissionBlocksTheFirstWakePost() = checkWake(Scenario.LostGrant)

    private fun observeCommands(vm: ChatViewModel, launches: MutableList<String>) {
        val runtime = ChatViewModel::class.java.getDeclaredField("runtimeController")
            .apply { isAccessible = true }.get(vm) as RuntimeController
        runtime.commandProcess = object : CommandProcess() {
            override suspend fun run(command: String, cwd: String, environment: Array<String>, timeoutMs: Long?,
                                     onOutput: ((String, String) -> Unit)?, memoryCapBytes: Long?,
                                     onChunk: ((Boolean, ByteArray, Int) -> Unit)?, onStarted: () -> Unit): CommandOutput {
                launches.add(cwd)
                onStarted()
                return CommandOutput(0, "command-ok", "", false, false, false)
            }
        }
    }

    private fun checkWake(case: Scenario) = runBlocking<Unit> {
        val store = ProviderStore(app, secrets, PreferenceDataStoreFactory.create(scope = disk) {
            File(app.cacheDir, "alarm-${UUID.randomUUID()}.preferences_pb")
        })
        val source = StoredProviderRuntimeSource(store, secrets)
        register(grant)
        store.save(plan)
        store.setActive(plan.id)
        val authority = "com.kaiser.rivet.alarm.test"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }).get()
        val note = File.createTempFile("test", ".txt", app.cacheDir).apply { writeText("Waiting") }
        docs.nodes["note"] = TestDocumentsProvider.Node("note.txt", "root", false, note)
        val first = SessionRunRegistry(app)
        val db = first.sessions
        val id = checkNotNull(db.create(tree.toString()).id)
        db.rename(id, "Notebook")
        db.setModelSelection(id, SessionModelSelection(plan.id, plan.model))
        WorkspaceSelection(app).select(tree, access or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"set","name":"set_alarm","arguments":"{\"time\":\"10hr\",\"message\":\"Check note.txt\"}"}}""")
        response("""{"type":"response.output_text.delta","delta":"Armed"}""")
        val ui = ChatViewModel(app, db, source, ::providerClient, runRegistry = first)
        val armed = try {
            withTimeout(15_000) {
                ui.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id }
                assertTrue(ui.send("Schedule a notebook check."))
                val state = ui.uiState.first { it.pendingApproval != null || it.error != null ||
                    !it.streaming && it.messages.lastOrNull()?.text == "Armed" }
                assertNull(state.pendingApproval)
                assertNull(state.error)
                first.activeRuns.first { it.isEmpty() }
                checkNotNull(AlarmStore(app, db).read(id)?.pending)
            }
        } finally {
            ui.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            first.scope.coroutineContext[Job]?.cancelAndJoin()
        }
        assertEquals(2, host.requestCount)
        val cold = SessionRunRegistry(app)
        try {
            note.writeText("NEW_STATUS_482")
            when (case) {
                Scenario.Read, Scenario.Shell, Scenario.RoutineShell -> Unit
                Scenario.Expired -> register(grant.copy(expiresInSec = 0))
                Scenario.WrongAccount -> register(grant.copy(sub = "account-2"))
                Scenario.NoScope -> register(grant.copy(scopes = listOf("openid")))
                Scenario.LostGrant -> app.contentResolver.releasePersistableUriPermission(tree, access)
            }
            val ticket = armed.makeDue(cold.sessions)
            // Full BrowserTools use BrowserSession's own ReaderService client; point this
            // fixture's session at the test-intercepted reader so the public reader path stays offline.
            BrowserSession::class.java.getDeclaredField("readerService").apply { isAccessible = true }
                .set(BrowserRuntime.forProject(app, null, tree.toString()), WakeReader.service)
            val launches = mutableListOf<String>()
            val checkingShell = case == Scenario.Shell || case == Scenario.RoutineShell
            if (checkingShell) {
                if (case == Scenario.RoutineShell) {
                    response(
                        """{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"public","name":"browser_open","arguments":"{\"url\":\"https://example.org/research#results\",\"mode\":\"reader\"}"}}""")
                    response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"status","name":"browser_status","arguments":"{}"}}""")
                } else response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"inspect","name":"list_processes","arguments":"{}"}}""")
                response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"shell","name":"run_command","arguments":"{\"command\":\"pwd\"}"}}""")
            } else response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"read","name":"read_file","arguments":"{\"path\":\"note.txt\"}"}}""")
            response("""{"type":"response.output_text.delta","delta":"Read complete"}""")
            withTimeout(15_000) {
                if (case == Scenario.Shell) {
                    val work = async {
                        runAlarm(app, ticket.id, ticket.jobId, cold, { true }) {
                            ChatViewModel(app, cold.sessions, source, ::providerClient, runRegistry = cold, alarmRunner = true)
                                .also { observeCommands(it, launches) }
                        }
                    }
                    val approval = withTimeout(10_000) { cold.approvals.pending.first { it != null } }!!
                    assertEquals("run_command", approval.call.name)
                    assertTrue(cold.approvals.resolve(approval.approvalToken, approved = false))
                    assertFalse(work.await())
                    assertFalse(runAlarm(app, ticket.id, ticket.jobId, cold, { true }) {
                        ChatViewModel(app, cold.sessions, source, ::providerClient, runRegistry = cold, alarmRunner = true)
                            .also { observeCommands(it, launches) }
                    })
                } else {
                    repeat(2) {
                        assertFalse(runAlarm(app, ticket.id, ticket.jobId, cold, { true }) {
                            ChatViewModel(app, cold.sessions, source, ::providerClient, runRegistry = cold, alarmRunner = true)
                                .also { if (checkingShell) observeCommands(it, launches) }
                        })
                    }
                }
            }
            val receipt = checkNotNull(AlarmStore(app, cold.sessions).read(id))
            if (checkingShell) {
                assertEquals(if (case == Scenario.RoutineShell) 6 else 5, host.requestCount)
                assertEquals(AlarmPhase.Completed, receipt.phase)
                val results = cold.sessions.load(id).messages.flatMap { it.toolResults }.associateBy { it.callId }
                val inspect = results.getValue(if (case == Scenario.RoutineShell) "public" else "inspect")
                val shell = results.getValue("shell")
                if (case == Scenario.Shell) {
                    assertTrue(inspect.content, !inspect.error && "processes" in inspect.content)
                    assertTrue(shell.content, shell.error && "denied" in shell.content)
                    assertTrue(launches.isEmpty())
                } else {
                    assertTrue(inspect.content, !inspect.error && "PUBLIC_FIXTURE_621" in inspect.content)
                    assertEquals(listOf("https://example.org/research"), publicGets)
                    val status = results.getValue("status")
                    assertTrue(status.content, !status.error && "\"alive\":" in status.content &&
                        "\"tier\":" in status.content)
                    assertTrue(shell.content, !shell.error && "command-ok" in shell.content)
                    assertEquals(1, launches.size)
                }
                assertNull(cold.approvals.pending.value)
                return@runBlocking
            }
            if (case != Scenario.Read) {
                assertEquals(2, host.requestCount)
                assertEquals(AlarmPhase.Blocked, receipt.phase)
                return@runBlocking
            }
            assertEquals(receipt.result, AlarmPhase.Completed, receipt.phase)
            assertEquals(4, host.requestCount)
            val bodies = List(4) {
                val post = checkNotNull(host.takeRequest(1, TimeUnit.SECONDS))
                assertNull(post.getHeader("Authorization"))
                Json.parseToJsonElement(post.body.readUtf8()).jsonObject
            }
            assertTrue(bodies.all { "background" !in it && "max_output_tokens" !in it &&
                it["model"]?.jsonPrimitive?.content == plan.model })
            val tools = bodies[2].getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertTrue("read_file" in tools && tools.containsAll(setOf("set_alarm", "list_alarms", "cancel_alarm")))
            val normalTools = Json.encodeToString(JsonElement.serializer(), bodies[0].getValue("tools"))
                .encodeToByteArray()
            val wakeTools = Json.encodeToString(JsonElement.serializer(), bodies[2].getValue("tools"))
                .encodeToByteArray()
            assertArrayEquals("wake tools must equal the normal turn's tools byte for byte",
                normalTools, wakeTools)
            println("HB_READ_WAKE_TOOLS_BYTES=${wakeTools.size}")
            assertEquals(bodies[2]["tools"], bodies[3]["tools"])
            val commands = setOf("run_command", "termux_command", "list_processes", "process_output")
            fun shell(body: JsonObject) = body.getValue("tools").jsonArray.filter {
                it.jsonObject.getValue("name").jsonPrimitive.content in commands
            }
            assertEquals(commands.size, shell(bodies.first()).size)
            assertEquals(shell(bodies.first()), shell(bodies[2]))
            assertTrue("Scheduled turn; not a new human message" in bodies[2].toString())
            assertTrue(bodies.take(3).none { "NEW_STATUS_482" in it.toString() })
            assertTrue("NEW_STATUS_482" in bodies[3].toString())
            assertEquals("Read complete", cold.sessions.load(id).messages.last().text)
            val counts = cold.sessions.usage(id).diagnostics()
            assertTrue(counts, "Plan POSTs: 4" in counts && "Retries: 0" in counts)
        } finally {
            cold.scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}

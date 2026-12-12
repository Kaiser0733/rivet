package com.kaiser.rivet.alarm

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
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
    private val interceptors = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }

    @Before fun setUp() {
        host.start(InetAddress.getByName("127.0.0.1"), 0)
        val loopback = "http://127.0.0.1:" + host.port + "/v1/responses"
        val local = Interceptor { chain ->
            val post = chain.request()
            check(post.method == "POST" && post.url.toString() == "https://api.openai.com/v1/responses")
            check(post.header("Authorization") == "Bearer fixture-only")
            chain.proceed(post.newBuilder().url(loopback).removeHeader("Authorization").build())
        }
        interceptors.set(http, listOf(local) + original)
        check(http.interceptors.first() === local)
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After fun cleanUp() = runBlocking<Unit> {
        interceptors.set(http, original)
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

    private enum class Scenario { Read, Expired, WrongAccount, NoScope, LostGrant }

    @Test fun wakeReadsNewNotebookContentsOnlyFromTheGrantedProject() = checkWake(Scenario.Read)
    @Test fun expiredAccessDoesNotRefreshOrSend() = checkWake(Scenario.Expired)
    @Test fun aDifferentAccountCannotTakeOverTheWake() = checkWake(Scenario.WrongAccount)
    @Test fun withdrawnPlanScopeCannotBeReplacedWithAnApiKey() = checkWake(Scenario.NoScope)
    @Test fun lostProjectPermissionBlocksTheFirstWakePost() = checkWake(Scenario.LostGrant)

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
                assertTrue(ui.enableModelAlarm(id))
                assertTrue(ui.send("Schedule a notebook check."))
                val state = ui.uiState.first { it.pendingApproval != null || it.error != null }
                ui.approve(checkNotNull(state.pendingApproval) { state.error.orEmpty() }.approvalToken)
                ui.uiState.first { !it.streaming && it.messages.lastOrNull()?.text == "Armed" }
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
                Scenario.Read -> Unit
                Scenario.Expired -> register(grant.copy(expiresInSec = 0))
                Scenario.WrongAccount -> register(grant.copy(sub = "account-2"))
                Scenario.NoScope -> register(grant.copy(scopes = listOf("openid")))
                Scenario.LostGrant -> app.contentResolver.releasePersistableUriPermission(tree, access)
            }
            val ticket = armed.makeDue(cold.sessions)
            response("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"read","name":"read_file","arguments":"{\"path\":\"note.txt\"}"}}""")
            response("""{"type":"response.output_text.delta","delta":"Read complete"}""")
            withTimeout(15_000) {
                repeat(2) {
                    assertFalse(runAlarm(app, ticket.id, ticket.jobId, cold, { true }) {
                        ChatViewModel(app, cold.sessions, source, ::providerClient, runRegistry = cold, alarmRunner = true)
                    })
                }
            }
            val receipt = checkNotNull(AlarmStore(app, cold.sessions).read(id))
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
            assertTrue("read_file" in tools && "set_alarm" !in tools)
            assertTrue("Not a new user request or approval" in bodies[2].toString())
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

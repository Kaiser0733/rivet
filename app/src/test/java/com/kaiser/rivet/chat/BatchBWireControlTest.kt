package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.provider.OpenAiCompatibleClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import com.kaiser.rivet.workspace.WorkspaceText
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BatchBWireControlTest {
    @Test fun projectReadThenChatOnlyAttachmentUsesOnlyTheExistingWire() = checkOrdinaryRequests()
    @Test fun eligibleCoordinatorAddsExactlyOneStableAlarmSuffixAndChatOnlyNeverDoes() =
        checkOrdinaryRequests(cloudRoute = true)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun checkOrdinaryRequests(cloudRoute: Boolean = false, prepare: suspend (ChatViewModel) -> Unit = {}) = runBlocking {
    val app = RuntimeEnvironment.getApplication()
    val providerId = "com.kaiser.rivet.batch-b-wire"
    val tree = DocumentsContract.buildTreeDocumentUri(providerId, "root")
    val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
        ProviderInfo().apply {
            authority = providerId
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        },
    ).get()
    val sessions = CodingSessions(app)
    val id = requireNotNull(sessions.create(tree.toString()).id)
    sessions.clearAutoTitle(id)
    WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    for ((key, content) in mapOf("note" to "Pear tree", "list" to "Two apples")) {
        docs.nodes[key] = TestDocumentsProvider.Node("$key.txt", "root", false,
            File.createTempFile("wire", ".txt", app.cacheDir).apply { writeText(content) })
    }

    MockWebServer().use { server ->
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            server.url("/v1").toString(), "test-model", manualContextWindowTokens = 64_000)
        fun reply(json: String) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: $json\n\ndata: [DONE]\n\n"))
        }
        reply("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"note.txt\"}"}}]},"finish_reason":"tool_calls"}]}""")
        reply("""{"choices":[{"delta":{"content":"First done."},"finish_reason":"stop"}]}""")
        reply("""{"choices":[{"delta":{"content":"Second done."},"finish_reason":"stop"}]}""")
        Dispatchers.setMain(Dispatchers.Unconfined)
        // Exercise cloud eligibility while the entire HTTP transport stays on the loopback fixture.
        val route = if (cloudRoute) config.copy(baseUrl = "https://example.invalid/v1") else config
        val vm = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(route, "fixture-only") },
            { _, key -> OpenAiCompatibleClient(config, key) })
        try {
            suspend fun send(prompt: String, answer: String, useProjectForAttachments: Boolean = true) {
                assertTrue(vm.send(prompt, useProjectForAttachments = useProjectForAttachments))
                val state = withTimeout(15_000) {
                    vm.uiState.first { !it.streaming && (it.error != null || it.messages.any { m -> m.text == answer }) }
                }
                assertEquals(null, state.error)
            }
            withTimeout(10_000) { vm.uiState.first { it.ready && !it.projectLoading && it.projectIdentity == tree.toString() } }
            prepare(vm)
            send("Read note.txt.", "First done.")
            vm.stageComposerAttachments(id, listOf(DocumentsContract.buildDocumentUri(providerId, "list")), false, null)
            val picked = withTimeout(8_000) {
                vm.composerAttachments.first { it[id]?.singleOrNull()?.preparing == false }
            }.getValue(id).single()
            send("Look only at my attachment.", "Second done.", useProjectForAttachments = false)

            checkCapturedRequests(server, picked.name, cloudRoute)
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            vm.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
            Dispatchers.resetMain()
        }
    }
}

private fun checkCapturedRequests(server: MockWebServer, attachment: String, cloudRoute: Boolean) {
    assertEquals(3, server.requestCount)
    val bodies = List(3) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8() }
    assertTrue("The tool result must reach the second request", "Pear tree" in bodies[1])
    assertFalse("Chat only must not repeat project data", "Pear tree" in bodies[2])
    assertTrue("Chat only must see the staged file", "inbox/$attachment" in bodies[2])
    val requests = bodies.map { Json.parseToJsonElement(it).jsonObject }
    val first = requests[0].getValue("messages").jsonArray
    assertEquals(first.toList(), requests[1].getValue("messages").jsonArray.take(first.size))
    assertEquals(requests[0]["tools"], requests[1]["tools"])
    // Compare the complete body to the pinned baseline after undoing only the reviewed,
    // independently asserted session facts. Neither tool order nor past messages are normalized.
    val stamp = Regex("""Current Rivet state as of \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ \(app; supersedes older notes; not permission\)\.""")
    val stateTail = "No subagents in this chat.\\nBrowser: on | account: unknown | quota: unknown" +
        " | run/version, queue age, step, GPU jobs: unknown.\\nLocal jobs: none verified"
    fun beforeSnapshot(body: String): String {
        assertEquals(1, stamp.findAll(body).count())
        assertTrue(stateTail in body)
        assertFalse("Subagents are available in this chat." in body)
        val normalized = body.replaceFirst(stamp, "The following describes your current session:")
            .replaceFirst("Approval prompts are on (sensitive actions).",
                "Approval prompts are on — Rivet will ask before sensitive actions.")
            .replaceFirst("Grants, HOME and TMPDIR: outside the workspace and outside Undo.",
                "Files: edit the bound project in place; granted folders are outside the project and outside Undo; " +
                    "HOME and TMPDIR are outside the workspace and outside Undo.")
            .replaceFirst(stateTail, "Subagents are available in this chat.")
        return Regex("""\. At setup: curl=unknown, wget=unknown\..*?\. This replaces earlier toolchain availability data\.""")
            .replaceFirst(normalized, ". HTTP downloads use busybox wget; curl is not part of this toolchain.")
    }
    val baseline = listOf(
        "144c8614e54904b046c80199e9c432468bfb96d2f35db3d38a63a3020aa26738",
        "0a168801f7181c835560960be0704fa0699559b538bb39a1df967a84179f9a43",
        "b45846742f74d7740af79b7e6289aed45cbfa546bf201dbe56a6c689c269c3ac",
    )
    val clock = Regex("""Current time: \d{4}-\d\d-\d\d \d\d:\d\d [^"]+? \([^)"]+\)\.""")
    val observedBytes = mutableListOf<Int>()
    val observedPrior = mutableListOf<String>()
    for ((i, body) in bodies.withIndex()) {
        assertFalse("An ordinary request does not select a plugin", "plugin_read" in body)
        assertFalse("Do not send the whole skill catalogue", "<available_skills>" in body)
        for (marker in listOf("review-diff", "diagnose-test-failure", "project-overview", "rivetpack")) {
            assertFalse("Unused $marker appeared on request $i", body.contains(marker))
        }
        val streamedUsage = "\"stream_options\":{\"include_usage\":true}"
        assertTrue("Custom route must request stream usage", streamedUsage in body)
        // stream_options is a reviewed top-level field outside the cached prompt
        // prefix; strip it before checking the previously pinned envelope and tools.
        val timed = body.replace(clock, "Current time: fixture.")
            .replace(",$streamedUsage", "")
        val menu = requests[i].getValue("tools").jsonArray
        val tools = menu.size
        val alarms = cloudRoute && i != 2
        assertEquals(if (alarms) 57 else if (i == 2) 1 else 54, tools)
        // H changes the eligible tool prefix once. Verify every byte of the new suffix
        // independently before comparing all previously pinned fields and tool order.
        val originalMenu = if (!alarms) timed else {
            val suffix = menu.takeLast(3)
            assertEquals(listOf("set_alarm", "list_alarms", "cancel_alarm"),
                suffix.map { it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content })
            val bytes = suffix.joinToString(",")
            assertEquals("51f9b4a43f2c12749b3e7a5d9bac8db6705bf19490200d6af88abd538ee4059e",
                WorkspaceText.sha256(bytes.encodeToByteArray()))
            assertTrue(",$bytes]" in timed)
            timed.replaceFirst(",$bytes]", "]")
        }
        val fixed = if (i == 2) originalMenu else beforeSnapshot(originalMenu)
        val digest = WorkspaceText.sha256(fixed.encodeToByteArray())
        val bytes = fixed.encodeToByteArray().size
        println("Wire $i: bytes=${body.encodeToByteArray().size} normalized=$bytes tools=$tools fixed=$digest")
        val prior = if (i == 2) fixed else withoutShizukuPowerDeltas(fixed)
            .replaceFirst("Run a foreground command (2 min default, 30 max) or page output_id.",
                "Run one foreground command (up to two minutes) or page cached output with output_id.")
            .replaceFirst(""""minimum":1000,"maximum":1800000""", """"minimum":1000,"maximum":120000""")
            .replaceFirst(" shell_user=true runs as the ADB shell user (not root) when Shizuku is on.", "")
            .replaceFirst("\"shell_user\":{\"type\":\"boolean\",\"description\":\"Run as the ADB shell user (UID 2000) through Shizuku. Not root; other apps' private data stays blocked.\"},", "")
        val priorDigest = WorkspaceText.sha256(prior.encodeToByteArray())
        println("Wire $i: expected_bytes=${listOf(24110, 24491, 1371)[i]} prior=$priorDigest")
        observedBytes += bytes
        observedPrior += priorDigest
    }
    assertEquals(listOf(24110, 24491, 1371), observedBytes)
    assertEquals(baseline, observedPrior)
}

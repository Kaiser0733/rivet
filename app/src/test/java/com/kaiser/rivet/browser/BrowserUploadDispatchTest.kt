package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.view.KeyEvent
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import com.kaiser.rivet.agent.ActionReplay
import com.kaiser.rivet.agent.AgentLoop
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolEffect
import com.kaiser.rivet.agent.ApprovalDecision
import com.kaiser.rivet.agent.ApprovalPolicy
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.agent.PreparedAgentTool
import com.kaiser.rivet.workspace.SafWorkspace
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserUploadDispatchTest {
    private lateinit var app: Application
    private lateinit var session: BrowserSession
    private lateinit var inbox: File
    private var location = "https://example.test:8443/datasets?private=1"

    private var taggedChooser = false
    private var chooserUris: List<Uri> = emptyList()
    private var beforeChooser: () -> Unit = {}
    private var chooserReturned = false

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = RuntimeEnvironment.getApplication()
        inbox = File(app.cacheDir, "input/one").apply { mkdirs() }
        File(inbox, "sample.csv").writeText("a,b\n")
        val manager = app.getSystemService(ActivityManager::class.java)!!
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowActivityManager>(manager)
            .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        begin("first-run")
        val view = object : WebView(app) {
            private var marker = ""
            override fun getUrl() = location
            override fun evaluateJavascript(script: String, cb: ValueCallback<String>?) {
                val arm = "const marker =" in script
                if (arm) marker = Regex("application/x-rivet-upload-[a-f0-9-]+").find(script.replace("\\/", "/"))!!.value
                cb?.onReceiveValue(if (arm) """{"accept":".csv","multiple":false}""" else "null")
            }
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_F9) {
                    check(taggedChooser) { "Unexpected file chooser" }
                    val params = object : FileChooserParams() {
                        override fun getMode() = MODE_OPEN
                        override fun getAcceptTypes() = arrayOf(".csv", marker)
                        override fun isCaptureEnabled() = false
                        override fun getTitle(): CharSequence? = null
                        override fun getFilenameHint(): String? = null
                        override fun createIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    }
                    beforeChooser()
                    webChromeClient!!.onShowFileChooser(this, {
                        chooserReturned = true
                        chooserUris = it.orEmpty().toList()
                    }, params)
                }
                return true
            }
        }
        view.layout(0, 0, 720, 1080)
        session.attach(view)
        view.webViewClient.onPageFinished(view, location)
    }

    @After fun teardown() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    // Exercise the old dispatcher too; pre-upload builds have no owned-run overload or scoped file source.
    private fun begin(id: String) {
        val scoped = BrowserSession::class.java.declaredMethods.firstOrNull {
            it.name.substringBefore('$') == "beginAgentRun" && it.parameterTypes.contentEquals(arrayOf(String::class.java, String::class.java))
        }
        if (scoped == null) session.beginAgentRun("uploader") else scoped.invoke(session, "uploader", id)
    }

    private fun tools(dir: File?): BrowserTools {
        val ctor = BrowserTools::class.java.constructors.singleOrNull { it.parameterTypes.contentEquals(arrayOf(
            BrowserSession::class.java, Context::class.java, SafWorkspace::class.java, File::class.java, String::class.java)) }
        return ctor?.newInstance(session, app, null, dir, "first-run") as? BrowserTools ?: BrowserTools(session)
    }
    private suspend fun upload(vararg paths: String, dir: File? = inbox): PreparedAgentTool {
        val args = JSONObject().put("selector", "#dataset").put("paths", JSONArray(paths.toList()))
        val prepared = tools(dir).prepare(AgentToolCall("offer", "browser_upload", args.toString()))
        assertNotNull("browser_upload was not dispatched", prepared)
        return prepared!!
    }

    @Test fun schemaAndDispatcherExposeTheFileInputAndPaths() {
        val tool = BrowserTools.definitions.singleOrNull { it.name == "browser_upload" }
        assertNotNull("Missing upload definition", tool)
        assertTrue("browser_upload" in BrowserTools.NAMES)
        val required = JSONObject(tool!!.parameters.toString()).getJSONArray("required")
        assertEquals(setOf("selector", "paths"), (0 until required.length()).map(required::getString).toSet())
    }

    @Test fun reviewShowsTheRealFilesAndDestinationAndUsesTheSendPolicy() = runBlocking {
        File(inbox, "second.csv").writeText("data,other\n")
        val tool = upload("inbox/sample.csv", "inbox/second.csv")
        if (tool.approval == null) fail(tool.execute().content)
        assertEquals(AgentToolEffect.BrowserAction, tool.effect)
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Ask, tool))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.BasicYolo, tool))
        assertEquals(ApprovalDecision.AskUser, ApprovalPolicy.decide(AutonomyMode.Yolo, tool))
        val details = tool.approval!!.detail
        for (value in listOf("https://example.test:8443", "#dataset", "sample.csv", "4 bytes, text/csv",
                "second.csv", "11 bytes, text/csv")) assertTrue(details, value in details)
        assertFalse("The page's query is not approval text", "private=1" in details)
        assertTrue("Approval must not have staged any bytes", File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
    }

    @Test fun replacingAFileWithTheSameNameAndSizeRefusesTheSend() = runBlocking {
        val prepared = upload("inbox/sample.csv")
        assertNotNull(prepared.approval)
        File(inbox, "sample.csv").writeText("b,a\n")
        val result = prepared.execute()
        assertTrue(result.content, result.error)
        assertEquals("browser_upload_changed", JSONObject(result.content).getString("error"))
        assertTrue(File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
    }

    @Test fun neitherOtherSessionsNorRawPhoneStorageAreUploadSources() = runBlocking {
        val other = File(inbox.parentFile, "two").apply { mkdirs() }
        val privateFile = File(other, "sample.csv").apply { writeText("other") }
        Files.createSymbolicLink(File(inbox, "link.csv").toPath(), privateFile.toPath())
        for (path in listOf("../two/sample.csv", privateFile.absolutePath, "content://other/files/a", "grants/other/sample.csv",
                "inbox/sub/sample.csv", "inbox/link.csv")) {
            val action = upload(path)
            assertNull(action.approval)
            assertTrue(path, action.execute().error)
        }
        val worker = upload("inbox/sample.csv", dir = null)
        assertNull(worker.approval)
        assertTrue(worker.execute().error)
    }

    @Test fun sizeLimitIsForTheWholeSelectionNotEachFile() = runBlocking {
        java.io.RandomAccessFile(File(inbox, "big.csv"), "rw").use { it.setLength(64L * 1024 * 1024) }
        val action = upload("inbox/sample.csv", "inbox/big.csv")
        assertNull(action.approval)
        val result = action.execute()
        assertTrue(result.error)
        assertEquals("browser_upload_limit", JSONObject(result.content).getString("error"))
        assertTrue(File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
    }

    @Test fun theToolReportsChooserDeliveryAndThePrivateBytesRemainReadableAfterReturn() = runBlocking {
        val action = upload("inbox/sample.csv")
        val info = ProviderInfo().apply { authority = "${app.packageName}.browser-uploads"; exported = false }
        val provider = Class.forName("com.kaiser.rivet.browser.BrowserUploadProvider").asSubclass(android.content.ContentProvider::class.java)
        Robolectric.buildContentProvider(provider).create(info)
        taggedChooser = true
        val result = action.execute()
        assertFalse(result.content, result.error)
        val reply = JSONObject(result.content)
        assertEquals("chooser", reply.getString("delivery"))
        assertEquals("https://example.test:8443", reply.getString("origin"))
        val delivered = reply.getJSONArray("files").getJSONObject(0)
        assertEquals("sample.csv", delivered.getString("name"))
        assertEquals(4L, delivered.getLong("size"))
        assertEquals("text/csv", delivered.getString("mime"))
        assertFalse("Do not put private URIs into the transcript", "content://" in result.content)
        val uri = chooserUris.single()
        assertEquals("text/csv", app.contentResolver.getType(uri))
        app.contentResolver.openInputStream(uri)!!.use { assertArrayEquals("a,b\n".toByteArray(), it.readBytes()) }
    }

    @Test fun withdrawnAgentGrantNeverReachesTheChooser() = runBlocking {
        val call = AgentToolCall("offer", "browser_upload",
            """{"selector":"#dataset","paths":["inbox/sample.csv"]}""")
        taggedChooser = true
        var grantLive = true
        beforeChooser = { grantLive = false }
        var requests = 0
        val loop = AgentLoop(
            requestModel = { _, _, _ ->
                if (requests++ == 0) AgentResponse(toolCalls = listOf(call))
                else AgentResponse(text = "Done")
            },
            prepareTool = { proposal -> checkNotNull(tools(inbox).prepare(proposal)) },
            requestApproval = { true },
            workspaceIsCurrent = { grantLive },
        )

        loop.run(listOf(AgentMessage.user("Offer the fixture file")), BrowserTools.definitions)

        assertFalse("The fixture must revoke the grant after the chooser is armed", grantLive)
        assertTrue("The actual picker callback must receive a result", chooserReturned)
        assertTrue("A withdrawn grant must deliver no file to the chooser", chooserUris.isEmpty())
    }

    @Test fun anOldTurnCannotPrepareOrFinishAnUploadInTheNextRun() = runBlocking {
        val first = upload("inbox/sample.csv")
        assertNotNull(first.approval)
        begin("next-run")
        val stale = upload("inbox/sample.csv")
        assertNull(stale.approval)
        assertTrue(stale.execute().error)
        assertTrue(first.execute().error)
        assertTrue(File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
    }

    @Test fun resumedModelCallDoesNotOfferPreviouslyDeliveredFilesAgain() = runBlocking {
        val first = AgentToolCall("first", "browser_upload", """{"selector":"#dataset","paths":["inbox/sample.csv"]}""")
        val initial = listOf(AgentMessage.user("Upload the file"), AgentMessage.assistant("", listOf(first)),
            AgentMessage.tools(listOf(AgentToolResult(first.id, first.name, """{"delivery":"chooser"}"""))))
        var calls = 0
        var reviews = 0
        var offers = 0
        taggedChooser = true
        beforeChooser = { offers++ }
        val loop = AgentLoop(requestModel = { _, _, _ ->
            if (calls++ == 0) AgentResponse(toolCalls = listOf(first.copy(id = "again"))) else AgentResponse(text = "Done")
        }, prepareTool = { call ->
            checkNotNull(tools(inbox).prepare(call)).also {
                assertNotNull("The test must resolve the actual file and input", it.approval)
                assertEquals(AgentToolEffect.BrowserAction, it.effect)
                assertEquals(ActionReplay.SingleAttempt, it.replay)
            }
        }, requestApproval = { reviews++; true })
        val result = loop.run(initial, BrowserTools.definitions)
        assertEquals("A replay must not ask a second time", 0, reviews)
        assertEquals("An acknowledged upload must not offer files again", 0, offers)
        assertTrue(chooserUris.isEmpty())
        assertTrue(File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
        assertEquals("Already done · browser_upload", result.messages.flatMap { it.toolResults }.single { it.callId == "again" }.summary)
    }

    @Test fun navigatingToAnotherOriginInvalidatesTheReview() = runBlocking {
        val action = upload("inbox/sample.csv")
        assertNotNull(action.approval)
        location = "https://unrelated.test/upload"
        val failure = action.execute()
        assertTrue(failure.content, failure.error)
        assertTrue(failure.content, JSONObject(failure.content).getString("error").startsWith("browser_upload_page"))
        assertTrue(File(app.cacheDir, "browser-uploads").list().isNullOrEmpty())
    }
}

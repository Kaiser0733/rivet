package com.kaiser.rivet.browser

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import com.kaiser.rivet.agent.AgentToolCall
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class BrowserUploadChooserTest {
    private val url = "https://example.test/upload"
    private val csv = Uri.parse("content://files/dataset.csv")
    private val png = Uri.parse("content://files/chart.PNG")
    private val human = Uri.parse("content://documents/user.csv")
    private lateinit var session: BrowserSession
    private lateinit var view: Page
    private var dom = """{"accept":".CSV","multiple":false}"""
    private var onActivate: () -> Unit = {}
    private var marker = ""
    private var handoffs = 0
    private val callbacks = mutableListOf<List<Uri>?>()

    private inner class Page(app: Application) : WebView(app) {
        override fun getUrl() = this@BrowserUploadChooserTest.url
        override fun evaluateJavascript(script: String, cb: ValueCallback<String>?) {
            if ("const marker =" in script) {
                marker = org.json.JSONTokener(script.substringAfter("const marker = ").substringBefore(';')).nextValue() as String
                cb?.onReceiveValue(dom)
            } else cb?.onReceiveValue("null")
        }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) onActivate()
            return true
        }
    }

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app: Application = RuntimeEnvironment.getApplication()
        Shadow.extract<ShadowActivityManager>(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(
            ActivityManager.MemoryInfo().apply { availMem = 3L shl 30 })
        session = BrowserSession(app, null)
        begin("chat", "turn-a")
        view = Page(app)
        view.layout(0, 0, 720, 1080)
        session.attach(view)
        view.webViewClient.onPageFinished(view, url)
    }

    private fun begin(chat: String, run: String) {
        if (session.javaClass.methods.any { it.name == "beginAgentRun" && it.parameterCount == 2 }) {
            session.beginAgentRun(chat, run)
        } else session.beginAgentRun(chat)
    }

    @After fun cleanup() {
        runBlocking { session.awaitPendingWorkForTest() }
        Dispatchers.resetMain()
    }

    private fun chooser(accept: String = ".csv,$marker", mode: Int = FileChooserParams.MODE_OPEN,
                        capture: Boolean = false): Boolean {
        val params = object : FileChooserParams() {
            override fun getMode() = mode
            override fun getAcceptTypes() = arrayOf(accept)
            override fun isCaptureEnabled() = capture
            override fun getTitle(): CharSequence? = null
            override fun getFilenameHint(): String? = null
            override fun createIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
        }
        return view.webChromeClient!!.onShowFileChooser(view, { callbacks += it?.toList() }, params)
    }

    private suspend fun attempt(files: List<Uri> = listOf(csv), run: String = "turn-a",
                                before: () -> Unit = {}): String {
        // On releases without the upload API, use the same tool name through their existing router.
        if (session.javaClass.methods.none { it.name.startsWith("uploadTarget") }) {
            val call = AgentToolCall("file", "browser_upload", "{}")
            return BrowserTools(session).prepare(call)?.execute()?.content ?: "unsupported_tool"
        }
        return UploadFixture.send(session, files, run, before) { handoffs++ }
    }

    @Test fun selectedInputReceivesTheStagedCsvOnceAndReportsItsMetadata() = runTest {
        onActivate = { chooser() }
        assertEquals("dataset.csv:32:text/csv", attempt())
        assertTrue(chooser())
        assertEquals(listOf(listOf(csv), null), callbacks)
        assertEquals(1, handoffs)
    }

    @Test fun matchingMimeWildcardAndExtensionDeliverTheWholeSetInOrder() = runTest {
        dom = """{"accept":".csv,image/*","multiple":true}"""
        onActivate = { chooser("IMAGE/*,.csv,$marker", FileChooserParams.MODE_OPEN_MULTIPLE) }
        assertEquals("dataset.csv:32:text/csv, chart.PNG:11:image/png", attempt(listOf(csv, png)))
        assertEquals(listOf(listOf(csv, png)), callbacks)
    }

    @Test fun csvOnlyInputRejectsPngBeforeOpeningItsChooser() = runTest {
        onActivate = { fail("A MIME mismatch must not activate the input") }
        assertEquals("browser_upload_type", attempt(listOf(png)))
        assertTrue(callbacks.isEmpty())
        assertEquals(0, handoffs)
    }

    @Test fun narrowerNativeFilterRejectsTheWholeSet() = runTest {
        dom = """{"accept":"","multiple":true}"""
        onActivate = { chooser("text/csv,$marker", FileChooserParams.MODE_OPEN_MULTIPLE) }
        assertEquals("browser_upload_type", attempt(listOf(csv, png)))
        assertEquals(listOf<List<Uri>?>(null), callbacks)
        assertEquals(0, handoffs)
    }

    @Test fun singleChooserRefusesMultipleFilesAndSaveModeRefusesFiles() = runTest {
        dom = """{"accept":"","multiple":true}"""
        onActivate = { chooser("*/*,$marker") }
        assertEquals("browser_upload_multiple", attempt(listOf(csv, png)))
        onActivate = { chooser("*/*,$marker", FileChooserParams.MODE_SAVE) }
        assertEquals("browser_upload_mode", attempt())
        assertEquals(listOf(null, null), callbacks)
    }

    @Test fun captureIsUnsupportedBeforeAndDuringChooserDispatch() = runTest {
        dom = """{"error":"capture"}"""
        onActivate = { fail("Do not activate a camera input") }
        assertEquals("browser_upload_capture", attempt())
        dom = """{"accept":"","multiple":false}"""
        onActivate = { chooser("*/*,$marker", capture = true) }
        assertEquals("browser_upload_capture", attempt())
        assertEquals(listOf<List<Uri>?>(null), callbacks)
    }

    @Test fun unrelatedChooserConsumesNoFilesAndDoesNotLeaveTheStageArmed() = runTest {
        onActivate = { chooser(".csv") }
        assertEquals("browser_upload_chooser", attempt())
        assertTrue(chooser())
        assertEquals(listOf(null, null), callbacks)
        assertEquals(0, handoffs)
    }

    @Test fun missingChooserExpiresAndTheNextUploadStartsClean() = runTest {
        assertEquals("browser_upload_expired", attempt())
        onActivate = { chooser() }
        assertEquals("dataset.csv:32:text/csv", attempt())
        assertEquals(listOf(listOf(csv)), callbacks)
    }

    @Test fun cancelledAttemptDoesNotAnswerALateChooser() = runTest {
        var started = false
        onActivate = { started = true }
        val call = async(start = CoroutineStart.UNDISPATCHED) { attempt() }
        assertTrue("The upload should be waiting for its chooser", started)
        call.cancelAndJoin()
        assertTrue(chooser())
        assertEquals(listOf<List<Uri>?>(null), callbacks)
        onActivate = { chooser() }
        assertEquals("dataset.csv:32:text/csv", attempt())
    }

    @Test fun aReloadDuringApprovalInvalidatesEvenTheSameUrl() = runTest {
        onActivate = { fail("A replacement document must not receive the previous approval") }
        assertEquals("browser_upload_page", attempt {
            view.webViewClient.onPageStarted(view, url, null)
            view.webViewClient.onPageFinished(view, url)
        })
    }

    @Test fun teardownWhileStagedRefusesALateChooser() = runTest {
        onActivate = { session.requestRendererTeardown(); chooser() }
        assertEquals("browser_upload_page", attempt())
        assertEquals(listOf<List<Uri>?>(null), callbacks)
    }

    @Test fun humanPickerIsNotCancelledByAnOversizedAcceptList() = runTest {
        session.endAgentRun()
        session.watch()
        if (session.javaClass.methods.any { it.name.startsWith("setUserFilePicker") }) {
            UploadFixture.humanPicker(session, human)
        }
        assertTrue(chooser(".csv,".repeat(1000)))
        assertEquals(listOf(listOf(human)), callbacks)
    }

    @Test fun anOlderTurnCannotCaptureTheOtherChatsPageOrEndTheNewRun() = runTest {
        begin("another-chat", "turn-b")
        assertEquals("browser_upload_page", attempt())
        if (session.javaClass.methods.any { it.name == "endAgentRun" && it.parameterCount == 1 }) {
            session.endAgentRun("turn-a")
        }
        onActivate = { chooser() }
        assertEquals("dataset.csv:32:text/csv", attempt(run = "turn-b"))
    }

    @Test fun aNewChatDoesNotSilentlyTakeTheBrowserFromTheUser() = runTest {
        session.watch()
        onActivate = { session.takeControl() }
        assertEquals("browser_user_driving", attempt())
        begin("another-chat", "turn-b")
        assertEquals(BrowserDriving.User, session.state.value.driving)
        assertEquals("browser_user_driving", attempt(run = "turn-b"))
        session.handBack()
        onActivate = { chooser() }
        assertEquals("dataset.csv:32:text/csv", attempt(run = "turn-b"))
    }

    @Test fun switchingChatsBetweenStagingAndCallbackDoesNotDeliverTheFiles() = runTest {
        onActivate = { begin("another-chat", "turn-b"); chooser() }
        assertEquals("browser_upload_page", attempt())
        assertEquals(listOf<List<Uri>?>(null), callbacks)
        assertEquals(0, handoffs)
    }

    @Test fun knownDeliveryWinsWhenTimeoutHasAlreadyWokenTheWaiter() = runTest {
        val result = if (session.javaClass.methods.any { it.name.startsWith("uploadTarget") }) {
            UploadFixture.completedAtTimeout(url, csv)
        } else attempt()
        assertEquals("dataset.csv", result)
    }

    @Test fun takeoverLeavesTheSystemPickerWithTheUser() = runTest {
        session.watch()
        if (session.javaClass.methods.any { it.name.startsWith("setUserFilePicker") }) {
            UploadFixture.humanPicker(session, human)
        }
        onActivate = {
            session.takeControl()
            assertTrue(chooser(".csv"))
        }
        assertEquals("browser_user_driving", attempt())
        assertEquals(listOf(listOf(human)), callbacks)
        assertEquals(0, handoffs)
        assertTrue(chooser())
        assertEquals(listOf(listOf(human), null), callbacks)
    }
}


private object UploadFixture {
    fun humanPicker(session: BrowserSession, human: Uri) {
        session.userFilePicker = { _, answer -> answer(arrayOf(human)); true }
    }

    suspend fun completedAtTimeout(url: String, csv: Uri): String {
        var now = 0L
        val slots = BrowserUploads { now }
        slots.bind("turn")
        val target = slots.target(url)
        val p = slots.stage(target, listOf(BrowserUploadFile(csv, "dataset.csv", 32, "text/csv")), { true }, {})
        slots.dispatch(p)
        slots.chooser(target, false, UploadInput(FileChooserParams.MODE_OPEN, false, listOf(p.marker))) {}
        now = p.deadline
        return p.outcomeAtTimeout().single().name
    }

    suspend fun send(session: BrowserSession, files: List<Uri>, run: String,
                     before: () -> Unit, onHandoff: () -> Unit): String {
        return try {
            val target = session.uploadTarget(run)
            before()
            val staged = files.map {
                BrowserUploadFile(it, it.lastPathSegment!!, if (it.lastPathSegment == "chart.PNG") 11 else 32,
                    if (it.lastPathSegment == "chart.PNG") "image/png" else "text/csv")
            }
            val got = session.upload(target, "#dataset", staged, onHandoff)
            got.joinToString { "${it.name}:${it.size}:${it.mimeType}" }
        } catch (f: BrowserFailure) { f.code }
    }
}

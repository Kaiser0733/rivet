package com.kaiser.rivet.ui.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.RivetTheme
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.fakes.BaseCursor
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Use the real screen, view models and editor. The only absent service is the model. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-port-night-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ComposerDockJiTTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()
    private lateinit var view: View
    private fun icon(name: String) = compose.onNodeWithContentDescription(name)
    private fun bounds(name: String) = icon(name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    private val editor get() = compose.onNode(hasSetTextAction())

    @Test fun editorLeadsAndAllActionsHaveOneBaseline() = screen {
        capture("empty")
        val actions = listOf("Attachments", "System prompt preset", "Change model", "Send").map(::bounds)
        for (action in actions) {
            assertEquals("The preset belongs on the action row", actions.first().center.y, action.center.y, 1f)
            assertTrue("The editor belongs above controls", editor.fetchSemanticsNode().boundsInRoot.bottom <= action.top)
        }
        for ((left, right) in actions.zipWithNext()) assertTrue(left.right <= right.left)
        icon("System prompt preset").performClick()
        compose.onNode(hasText("Default") and hasText("Use this chat’s original instructions.")).assertIsDisplayed()
    }

    @Test fun modelAndEffortOpenFromTheirSharedLabel() = screen {
        compose.onNodeWithText("step-5-preview", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Max", substring = true).assertIsDisplayed()
        icon("Change model").performClick()
        compose.onNodeWithText("Model").assertIsDisplayed()
        compose.onNodeWithText("Reasoning").assertIsDisplayed()
    }

    @Test fun typingAndStreamKeepTheSameActionAnchor() = screen {
        val send = bounds("Send")
        editor.performTouchInput { click(percentOffset(.9f, .4f)) }.assertIsFocused()
        editor.performTextInput("Explain this change.")
        capture("typing")
        assertEquals(send, bounds("Send"))
        icon("Send").assertIsEnabled().performClick()
        compose.waitForDisplayed(icon("Stop"))
        compose.waitForDisplayed(compose.onNodeWithText("Ask Rivet…"))
        capture("streaming")
        assertEquals(send, bounds("Stop"))
        editor.performTextInput("One more thing")
        icon("Send").assertIsDisplayed().assertIsEnabled()
        icon("Stop").assertIsDisplayed().performClick()
    }

    @Test fun imeAndLongDraftKeepContextFolderAndActionsAboveTheKeyboard() = screen {
        editor.performClick().assertIsFocused()
        val keyboard = (view.height * .42f).toInt()
        compose.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .setVisible(WindowInsetsCompat.Type.ime(), true).build())
        }
        compose.waitForIdle()
        editor.performTextInput("Explain the change.\nKeep it short.")
        capture("keyboard")
        val bottom = view.height - keyboard
        val state = compose.onNodeWithText("Current state")
        assertTrue("Current state behind IME", state.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom <= bottom)
        assertTrue("Folder behind IME", bounds("Projects").bottom <= bottom)
        val send = bounds("Send")
        val twoLines = editor.fetchSemanticsNode().boundsInRoot.height
        editor.performTextReplacement("Draft line\n".repeat(8))
        val capped = editor.fetchSemanticsNode().boundsInRoot.height
        assertTrue(capped > twoLines)
        editor.performTextReplacement("Draft line\n".repeat(28) + "End")
        capture("long-draft")
        assertEquals(capped, editor.fetchSemanticsNode().boundsInRoot.height, 1f)
        assertEquals(send, bounds("Send"))
        state.assertIsDisplayed().performClick()
        compose.onNodeWithText("Close", useUnmergedTree = true).performClick()
    }

    @Suppress("DEPRECATION")
    @Test fun attachmentsAppearAboveTheDraftAndCanBeRemoved() = screen { chat ->
        val uri = DocumentsContract.buildDocumentUri("com.kaiser.rivet.composer.test", "notes")
        val resolver = shadowOf(RuntimeEnvironment.getApplication().contentResolver)
        resolver.setCursor(uri, object : BaseCursor() {
            override fun moveToFirst() = true
            override fun getString(columnIndex: Int) = "notes.txt"
            override fun close() = Unit
        })
        resolver.registerInputStreamSupplier(uri) { "Release notes".byteInputStream() }
        val session = chat.uiState.value.currentSessionId
        chat.stageComposerAttachments(session, listOf(uri), false, null)
        compose.waitUntil(8_000) {
            chat.composerAttachments.value[session]?.singleOrNull()?.preparing != true
        }
        val imported = requireNotNull(chat.composerAttachments.value[session]?.singleOrNull()) {
            chat.uiState.value.attachmentRefusal ?: "Expected the selected attachment"
        }
        val remove = "Remove ${imported.name}"
        compose.waitForDisplayed(icon(remove))
        editor.performTextInput("Summarize the notes.")
        capture("attachment")
        assertTrue(bounds(remove).bottom <= editor.fetchSemanticsNode().boundsInRoot.top)
        icon(remove).performClick()
        icon(remove).assertDoesNotExist()
        compose.onNodeWithText("Summarize the notes.").assertIsDisplayed()
        icon("Attachments").assertIsEnabled().performClick()
        compose.onNodeWithText("Camera").assertIsDisplayed()
    }

    @Suppress("DEPRECATION")
    @Test fun boundProjectAttachmentDefaultsToUsingProject() = screen(folder = true) { chat ->
        val uri = DocumentsContract.buildDocumentUri("com.kaiser.rivet.composer.test", "legs")
        val resolver = shadowOf(RuntimeEnvironment.getApplication().contentResolver)
        resolver.setCursor(uri, object : BaseCursor() {
            override fun moveToFirst() = true
            override fun getString(columnIndex: Int) = "legs.png"
            override fun close() = Unit
        })
        resolver.registerInputStreamSupplier(uri) { "image".byteInputStream() }
        val session = chat.uiState.value.currentSessionId
        chat.stageComposerAttachments(session, listOf(uri), false, null)
        compose.waitUntil(8_000) {
            chat.composerAttachments.value[session]?.singleOrNull()?.preparing != true
        }
        compose.waitForDisplayed(compose.onNode(hasText("Use project") and isSelectable()))
        compose.onNode(hasText("Use project") and isSelectable()).assertIsSelected()
        compose.onNode(hasText("Chat only") and isSelectable()).assertIsNotSelected()
    }

    @Test @Config(qualifiers = "w800dp-h1280dp-port-night-hdpi")
    fun wideNewChatKeepsTheChosenFolderReachable() = screen(folder = true) {
        compose.waitForDisplayed(icon("/storage/emulated/0/VM"))
        capture("wide")
        val preset = bounds("System prompt preset")
        assertEquals(bounds("Send").center.y, preset.center.y, 1f)
        icon("/storage/emulated/0/VM").performClick()
        assertTrue(projectsOpened)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-night-xhdpi")
    fun narrowEditorKeepsMenuAboveTheFieldAndOffTheActionRow() = screen {
        editor.performTextInput("/go")
        capture("narrow-command")
        assertTrue(editor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom <= bounds("System prompt preset").top)
        icon("Send").assertIsDisplayed()
        icon("Change model").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w780dp-h360dp-land-night-xhdpi")
    fun landscapeSuggestsStartersWithoutPushingTheEditorAway() = screen {
        compose.waitForDisplayed(compose.onNodeWithText("Build a voxel world"))
        capture("landscape")
        icon("Change model").assertIsDisplayed()
        editor.assertIsDisplayed()
        icon("Send").assertIsDisplayed()
        icon("Projects").assertIsDisplayed()
    }

    private var projectsOpened = false

    private fun screen(folder: Boolean = false, walk: (ChatViewModel) -> Unit) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val model = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Local fixture",
            "https://example.invalid/v1", "step-5-preview", ReasoningLevel.Max)
        val providers = ComposerProviderFixture(app, files.newFolder(), model)
        val sessions = CodingSessions(app)
        if (folder) {
            val authority = "com.android.externalstorage.documents"
            val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
                ProviderInfo().apply {
                    this.authority = authority
                    exported = true
                    grantUriPermissions = true
                    readPermission = "android.permission.MANAGE_DOCUMENTS"
                    writePermission = readPermission
                }).get()
            provider.nodes["primary:VM"] = provider.nodes.getValue("root").copy(name = "VM")
            val tree = DocumentsContract.buildTreeDocumentUri(authority, "primary:VM")
            runBlocking {
                WorkspaceSelection(app).select(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                sessions.create(tree.toString())
            }
        }
        val chat = ChatViewModel(app, sessions, ProviderRuntimeSource {
            ProviderRuntimeResult.Ready(model, "fixture")
        }, { _, _ -> object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "OK")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                if (request.system.startsWith("Generate a concise title")) return AgentResponse("Review")
                onDelta("The change keeps your draft local.")
                awaitCancellation()
            }
        } })
        try {
            runBlocking { withTimeout(15_000) {
                chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId != null }
            } }
            compose.setContent {
                val root = LocalView.current
                SideEffect { view = root }
                RivetTheme {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        ChatScreen(chat, providers.model, {}, {}, { projectsOpened = true })
                    }
                }
            }
            compose.waitForDisplayed(icon("System prompt preset"))
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                runCatching { icon("System prompt preset").assertIsEnabled() }.isSuccess
            }
            compose.waitForDisplayed(compose.onNodeWithText("Build a voxel world"))
            walk(chat)
        } finally {
            runCatching { compose.waitForIdle() }
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.model.viewModelScope).forEach {
                    it.coroutineContext[Job]?.cancelAndJoin()
                }
            }
            providers.close()
            Dispatchers.resetMain()
        }
    }

    private fun capture(name: String) {
        val directory = System.getProperty("rivet.composer.capture")?.takeIf { it.isNotEmpty() } ?: return
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}

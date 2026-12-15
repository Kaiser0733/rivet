package com.kaiser.rivet.ui.chat

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kaiser.rivet.ui.workspace.ProjectsScreen
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AutonomyMode
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w800dp-h650dp")
class ChatAutonomyIndicatorTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useTestDispatcher() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun restoreDispatcher() = Dispatchers.resetMain()

    private fun chatViewModel(app: Application, sessions: CodingSessions = CodingSessions(app)) =
        ChatViewModel(app, sessions, ProviderRuntimeSource { ProviderRuntimeResult.Failure("No provider") },
            { _, _ -> error("This fixture does not send a turn") })

    @Test fun activeAutonomyIsVisibleWithoutMovingTheComposer() {
        val app = RuntimeEnvironment.getApplication()
        val chat = chatViewModel(app)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val mode = mutableStateOf(AutonomyMode.Ask)
        val width = mutableStateOf(320.dp)
        try {
            runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready } } }
            compose.setContent {
                Box(Modifier.size(width.value, 540.dp)) {
                    ChatScreen(chat, providers, {}, {}, {}, autonomyMode = mode.value)
                }
            }
            for (laneWidth in listOf(320.dp, 720.dp)) {
                compose.runOnIdle { width.value = laneWidth; mode.value = AutonomyMode.Ask }
                // Warm the first layout in both indicator states so a delayed inset pass
                // cannot land between the two measurements and look like an indicator move.
                compose.runOnIdle { mode.value = AutonomyMode.BasicYolo }
                compose.onNodeWithText("Basic YOLO").assertIsDisplayed()
                compose.runOnIdle { mode.value = AutonomyMode.Ask }
                compose.onNodeWithText("YOLO").assertDoesNotExist()
                compose.onNodeWithText("Basic YOLO").assertDoesNotExist()
                val composer = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot

                compose.runOnIdle { mode.value = AutonomyMode.Yolo }
                compose.onNodeWithText("YOLO").assertIsDisplayed()
                assertEquals(composer, compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot)

                compose.runOnIdle { mode.value = AutonomyMode.BasicYolo }
                compose.onNodeWithText("Basic YOLO").assertIsDisplayed()
                assertEquals(composer, compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot)
            }
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.viewModelScope.cancel()
        }
    }

    @Test fun workingFolderShowsWhichBotDirectoryIsBound() {
        val app = RuntimeEnvironment.getApplication()
        val authority = "com.android.externalstorage.documents"
        val provider = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }).get()
        val root = provider.nodes.getValue("root").copy(name = "Bot")
        val parentTree = DocumentsContract.buildTreeDocumentUri(authority, "primary:Bot")
        val nestedTree = DocumentsContract.buildTreeDocumentUri(authority, "primary:Clients/Bot")
        provider.nodes["primary:Bot"] = root
        provider.nodes["primary:Clients/Bot"] = root
        val sessions = CodingSessions(app)
        val nestedId = runBlocking {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            WorkspaceSelection(app).select(parentTree, flags)
            WorkspaceSelection(app).select(nestedTree, flags)
            val nested = requireNotNull(sessions.create(nestedTree.toString()).id)
            sessions.create(parentTree.toString())
            nested
        }
        val chat = chatViewModel(app, sessions)
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val width = mutableStateOf(720.dp)
        val projects = mutableStateOf(false)
        try {
            val ready = runBlocking { withTimeout(15_000) { chat.uiState.first { it.ready && !it.projectLoading } } }
            assertEquals(ready.error, parentTree.toString(), ready.currentSessionWorkspaceId)
            compose.setContent {
                Box(Modifier.size(width.value, 540.dp)) {
                    if (projects.value) ProjectsScreen(chat) { projects.value = false }
                    else ChatScreen(chat, providers, {}, {}, { projects.value = true })
                }
            }
            compose.onNodeWithContentDescription("/storage/emulated/0/Bot").assertIsDisplayed()
            compose.onNodeWithText("/Bot").assertIsDisplayed()
            val nestedFolder = compose.onNode(hasText("Clients/Bot") and
                hasContentDescription("/storage/emulated/0/Clients/Bot"))
            compose.runOnIdle { chat.resumeSession(nestedId) }
            compose.waitUntil(10_000) { nestedFolder.isDisplayed() }
            assertEquals(nestedTree.toString(), chat.uiState.value.currentSessionWorkspaceId)
            compose.runOnIdle { width.value = 320.dp }
            nestedFolder.assertIsDisplayed().performClick()
            compose.onNodeWithText("Clear working folder").performScrollTo().performClick()
            val unboundFolder = compose.onNodeWithContentDescription("Projects")
            compose.waitUntil(10_000) { unboundFolder.isDisplayed() }
            nestedFolder.assertDoesNotExist()
            assertEquals(false, projects.value)
            assertEquals(null, chat.uiState.value.currentSessionWorkspaceId)
            assertEquals(null, runBlocking { sessions.loadSelected(null).workspaceId })

            compose.runOnIdle { chat.resumeSession(nestedId) }
            // A session binding becomes visible to direct ViewModel reads before
            // collectAsState and the transitioning composer have displayed it.
            compose.waitUntil(10_000) { nestedFolder.isDisplayed() }
            assertEquals(nestedId, chat.uiState.value.currentSessionId)
            assertEquals(nestedTree.toString(), chat.uiState.value.projectIdentity)
            assertEquals(nestedTree.toString(), runBlocking { sessions.loadSelected(null).workspaceId })
            val grants = app.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission && it.isWritePermission }.map { it.uri }.toSet()
            assertEquals(setOf(parentTree, nestedTree), grants.intersect(setOf(parentTree, nestedTree)))
        } finally {
            chat.viewModelScope.cancel()
            chat.runRegistry.scope.cancel()
            providers.viewModelScope.cancel()
        }
    }
}

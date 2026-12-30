package com.kaiser.rivet.ui.provider

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.RivetApp
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h720dp")
class ChatPackPickerTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    private val item = "example.project-overview / overview"
    private val armed = "Next task: $item · Remove"

    private fun await(label: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(label).assertIsDisplayed() }.isSuccess
        }
    }

    private fun select() {
        compose.onNode(hasSetTextAction()).performTextInput("/ove")
        await(item)
        compose.onNodeWithText(item).performClick()
        await(armed)
    }

    private fun withEnabledPack(test: (ChatViewModel, List<AgentRequest>) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val id = "com.kaiser.rivet.settings-pack"
        val uri = DocumentsContract.buildTreeDocumentUri(id, "root")
        val docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                authority = id
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            }).get()
        fun file(name: String) {
            docs.nodes[name] = TestDocumentsProvider.Node(name, "root", false,
                File.createTempFile("project", ".txt", app.cacheDir).apply { writeText("Not a summary.") })
        }
        file("README.md")
        file("build.gradle.kts")
        file("private-notes.txt")
        val sessions = CodingSessions(app)
        runBlocking {
            sessions.clearAutoTitle(requireNotNull(sessions.create(uri.toString()).id))
            WorkspaceSelection(app).select(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        val requests = CopyOnWriteArrayList<AgentRequest>()
        val fixture = object : ProviderClient {
            override suspend fun listModels() = emptyList<ModelInfo>()
            override suspend fun testConnection() = TestResult(true, "fixture")
            override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                             onDelta: (String) -> Unit): AgentResponse {
                requests += request
                if (requests.size == 1) awaitCancellation()
                return AgentResponse(text = "Another task finished.")
            }
        }
        val cfg = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
            "https://example.invalid/v1", "fixture-model", manualContextWindowTokens = 64_000)
        val chat = ChatViewModel(app, sessions,
            ProviderRuntimeSource { ProviderRuntimeResult.Ready(cfg, "fixture") }, { _, _ -> fixture })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val show = mutableStateOf(true)
        try {
            runBlocking {
                withTimeout(10_000) {
                    chat.uiState.first { it.ready && !it.projectLoading && it.projectIdentity == uri.toString() }
                }
                val store = PluginPackStore(File(app.noBackupFilesDir, "plugin-packs-v1"))
                val review = store.reviewSample()
                store.install(review)
                store.enable(review.candidate.index, requireNotNull(chat.pluginProject()).stamp)
            }
            compose.setContent { if (show.value) RivetApp("test", chat, providers, models) }
            test(chat, requests)
        } finally {
            compose.runOnIdle { show.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }

    @Test fun selectStopAndThenSendAnotherTaskThroughTheComposer() =
        withEnabledPack { chat, requests ->
            select()
            compose.onNodeWithText(armed).performClick()
            assertNull(chat.armedPack.value)
            assertTrue(requests.isEmpty())
            select()
            assertTrue(requests.isEmpty())
            compose.onNode(hasSetTextAction()).performTextInput("Summarize.")
            compose.onNodeWithContentDescription("Send").performClick()
            compose.waitUntil(12_000) { requests.size == 1 }
            assertEquals(1, requests.first().tools.count { it.name == "plugin_read" })
            compose.onNodeWithText(armed).assertDoesNotExist()
            compose.onNodeWithContentDescription("Stop").performClick()
            compose.waitUntil(10_000) { !chat.uiState.value.streaming && !chat.runRegistry.hasActiveRuns() }
            compose.onNode(hasSetTextAction()).performTextInput("/rev")
            await("review-diff")
            compose.onNodeWithText("review-diff").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Check the patch.")
            compose.onNodeWithContentDescription("Send").performClick()
            compose.waitUntil(12_000) { !chat.uiState.value.streaming && requests.size >= 2 }
            assertEquals(2, requests.size)
            assertEquals(0, requests.last().tools.count { it.name == "plugin_read" })
            assertEquals(1, requests.last().messages.count { "A useful finding" in it.text })
        }

    private fun tap(label: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(label).performScrollTo().assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText(label).performClick()
    }

    private fun selectAndOpenPlugins() {
        select()
        compose.onNodeWithContentDescription("Open sidebar").performClick()
        compose.onNodeWithText("Settings").performClick()
        tap("Plugins")
    }

    @Test fun cancellingKeepsTheSelectionButReplacingIdenticalBytesRevokesIt() =
        withEnabledPack { chat, requests ->
            selectAndOpenPlugins()
            val original = requireNotNull(chat.armedPack.value)
            tap("Review sample")
            tap("Cancel")
            await("Project overview")
            assertEquals(original, chat.armedPack.value)
            tap("Review sample")
            await("Review replacement")
            compose.onNode(hasText("Replace", substring = true) and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                runCatching {
                    compose.onNodeWithText("Review replacement").assertDoesNotExist()
                    compose.onNodeWithText("example.project-overview · 1.0.0", substring = true).assertExists()
                }.isSuccess
            }
            assertNull(chat.armedPack.value)
            assertTrue(chat.packChoices.value.isEmpty())
            assertTrue(requests.isEmpty())
        }

    @Test fun removingAnEnabledPackDropsItsPendingSelection() =
        withEnabledPack { chat, requests ->
            selectAndOpenPlugins()
            tap("Project overview")
            tap("Remove")
            tap("Remove pack")
            await("No packs installed")
            assertNull(chat.armedPack.value)
            assertTrue(chat.packChoices.value.isEmpty())
            assertTrue(requests.isEmpty())
        }

    @Test fun disablingThePackDropsItsPendingSelectionBeforeReturningToTheComposer() =
        withEnabledPack { chat, requests ->
            selectAndOpenPlugins()
            tap("Project overview")
            tap("Disable for this project")
            tap("Enable for this project")
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText("Disable for this project").assertExists() }.isSuccess
            }
            assertNull("Re-enabling must not bring the pending selection back", chat.armedPack.value)
            assertTrue(chat.packChoices.value.isEmpty())
            repeat(2) { compose.onNodeWithContentDescription("Back").performClick() }
            compose.onNodeWithContentDescription("Open sidebar").assertExists()
            compose.onNodeWithText(armed).assertDoesNotExist()
            assertTrue(requests.isEmpty())
        }
}

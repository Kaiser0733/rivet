package com.kaiser.rivet.chat

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.globalSkillsRoot
import com.kaiser.rivet.storage.SkillPreferenceStore
import com.kaiser.rivet.storage.SkillUse
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.ModelInfo
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.storage.SessionModelSelection
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PluginCoordinatorTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var chat: ChatViewModel
    private lateinit var docs: TestDocumentsProvider
    private lateinit var store: PluginPackStore
    private lateinit var scope: String
    private lateinit var id: String
    private val requests = CopyOnWriteArrayList<AgentRequest>()
    private val arrived = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val requestRead = AgentToolCall("overview", "plugin_read", "{}")
    private var config = ProviderConfig("fixture", ProviderType.OpenAiCompatible, "Fixture",
        "https://example.invalid/v1", "fixture-model", manualContextWindowTokens = 64_000)
    private val route = ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "fixture") }
    private val provider = object : ProviderClient {
        override suspend fun listModels() = emptyList<ModelInfo>()
        override suspend fun testConnection() = TestResult(true, "fixture")
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            requests += request
            if (requests.size == 1) {
                arrived.complete(Unit)
                release.await()
                return AgentResponse(toolCalls = listOf(requestRead))
            }
            return AgentResponse(text = "Done ${requests.size}.")
        }
    }

    @Before fun prepare() = runBlocking<Unit> {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val authorityName = "com.kaiser.rivet.coordinator-pack"
        val uri = DocumentsContract.buildTreeDocumentUri(authorityName, "root")
        docs = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(
            ProviderInfo().apply {
                authority = authorityName
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            }).get()
        for (name in listOf("build.gradle.kts", "private-notes.txt")) {
            docs.nodes[name] = TestDocumentsProvider.Node(name, "root", false,
                File.createTempFile("summary", ".txt", app.cacheDir).apply { writeText("Not a summary.") })
        }
        val sessions = CodingSessions(app)
        id = requireNotNull(sessions.create(uri.toString()).id)
        sessions.clearAutoTitle(id)
        WorkspaceSelection(app).select(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        open()
        scope = requireNotNull(chat.pluginProject()).stamp
        store = PluginPackStore(File(app.noBackupFilesDir, "plugin-packs-v1"))
        store.install(store.reviewSample())
        store.enable(store.installed().single(), scope)
        chat.refreshSkillCatalog()
        assertEquals("example.project-overview / overview", chat.packChoices.value.single().label)
        assertTrue(requests.isEmpty())
    }

    private suspend fun open() {
        chat = ChatViewModel(app, CodingSessions(app), route, { _, _ -> provider })
        withTimeout(12_000) {
            chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId == id && it.projectIdentity != null }
        }
    }

    private suspend fun shut() {
        chat.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        chat.runRegistry.scope.coroutineContext[Job]?.cancelAndJoin()
    }

    @After fun close() = runBlocking {
        if (::chat.isInitialized) shut()
        Dispatchers.resetMain()
    }

    private suspend fun startSelected() {
        assertTrue(chat.armPack(chat.packChoices.value.single()))
        assertTrue(chat.send("Summarize."))
        withTimeout(10_000) { arrived.await() }
        assertEquals(1, requests.single().tools.count { it.name == requestRead.name })
        assertNull(chat.armedPack.value)
        assertTrue(requests.single().messages.all { it.composerPack == null && it.composerSkillRevision == null })
    }

    private suspend fun done(expected: String) {
        val end = withTimeout(12_000) {
            chat.uiState.first { !it.streaming && (it.error != null || it.messages.any { m -> m.text == expected }) }
        }
        assertNull(end.error)
        withTimeout(10_000) { chat.runRegistry.activeRuns.first { id !in it } }
    }

    private suspend fun choose(next: ProviderConfig) {
        config = next
        val selection = SessionModelSelection(next.id, next.model)
        chat.setSessionModel(id, selection)
        val sessions = CodingSessions(app)
        withTimeout(5_000) { while (sessions.modelSelection(id) != selection) delay(10) }
    }

    @Test fun pickerCarriesHistoryButNotOneTurnPermissionsAcrossProvidersAndBack() = runBlocking<Unit> {
        startSelected()
        release.complete(Unit)
        done("Done 2.")
        val first = config
        choose(config.copy(id = "other", model = "next", type = ProviderType.Anthropic,
            baseUrl = "https://other.example.invalid"))
        assertEquals("Choosing is not sending", 2, requests.size)
        shut()
        open()
        assertTrue(chat.send("What was the answer?"))
        done("Done 3.")
        assertEquals(id, chat.uiState.value.currentSessionId)
        val sent = requests.last()
        assertEquals("next", sent.model)
        assertEquals(1, sent.messages.count { it.text == "Summarize." })
        assertEquals(1, sent.messages.count { it.text == "Done 2." })
        assertEquals(1, sent.messages.flatMap { it.toolCalls }.count { it.id == "overview" })
        assertEquals(1, sent.messages.flatMap { it.toolResults }.count { it.name == "plugin_read" })
        assertFalse(sent.tools.any { it.name == "plugin_read" })
        assertTrue(sent.tools.any { it.name == "read_file" })
        choose(first)
        assertTrue(chat.send("And now?"))
        done("Done 4.")
        assertEquals(first.model, requests.last().model)
        assertEquals(4, requests.size)
        assertTrue(requests.last().messages.any { it.text == "Done 3." })
        store.disable(store.installed().single(), scope)
        choose(first.copy(model = "third"))
        assertTrue(chat.send("Must not disclose."))
        withTimeout(12_000) { chat.uiState.first { !it.streaming && it.error != null } }
        assertEquals(4, requests.size)
    }

    @Test fun aSavedDefaultCannotTransferPluginHistoryWithoutAPickerGesture() = runBlocking<Unit> {
        startSelected()
        release.complete(Unit)
        done("Done 2.")
        shut()
        config = config.copy(id = "fallback", baseUrl = "https://other.example.invalid")
        CodingSessions(app).setModelSelection(id, SessionModelSelection(config.id, config.model))
        open()
        assertTrue(chat.send("Do not transfer yet."))
        withTimeout(12_000) { chat.uiState.first { !it.streaming && it.error != null } }
        assertEquals(2, requests.size)
        assertNotNull(chat.uiState.value.error)
    }

    @Test fun pickerDoesNotPermitChangingTheChosenEndpointAfterwards() = runBlocking<Unit> {
        startSelected()
        release.complete(Unit)
        done("Done 2.")
        choose(config.copy(id = "other", model = "next", baseUrl = "https://other.example.invalid"))
        config = config.copy(baseUrl = "https://changed.example.invalid")
        assertTrue(chat.send("Do not redirect."))
        withTimeout(12_000) { chat.uiState.first { !it.streaming && it.error != null } }
        assertEquals(2, requests.size)
        assertNotNull(chat.uiState.value.error)
    }

    @Test fun projectReadIsForOneTaskAndRevocationSurvivesReopening() = runBlocking<Unit> {
        startSelected()
        release.complete(Unit)
        done("Done 2.")
        assertEquals(2, requests.size)
        val receipt = requests[1].messages.flatMap { it.toolResults }.single()
        assertFalse(receipt.content, receipt.error)
        assertEquals("""{"reads":[{"top_level":["build.gradle.kts"]},{"projection":"android","build_file":"build.gradle.kts"}]}""",
            receipt.content)
        assertEquals(requests[0].tools, requests[1].tools)
        assertTrue(chat.send("Another question."))
        done("Done 3.")
        assertEquals(3, requests.size)
        assertFalse(requests.last().tools.any { it.name == requestRead.name })
        shut()
        store.disable(store.installed().single(), scope)
        open()
        assertTrue(chat.uiState.value.messages.any { it.text == "Done 2." })
        assertTrue(chat.send("Continue."))
        val end = withTimeout(12_000) {
            chat.uiState.first { !it.streaming && (it.error != null || it.messages.any { m -> m.text == "Done 4." }) }
        }
        assertEquals("Do not disclose revoked history", 3, requests.size)
        assertNotNull(end.error)
    }

    @Test fun disablingWhileTheProviderIsThinkingPreventsTheProjectRead() = runBlocking<Unit> {
        startSelected()
        val before = docs.childQueries
        store.disable(store.installed().single(), scope)
        release.complete(Unit)
        withTimeout(12_000) { chat.uiState.first { !it.streaming } }
        assertEquals("No project read after revocation", before, docs.childQueries)
        assertEquals("No tool follow-up after revocation", 1, requests.size)
    }

    @Test fun aModelRequestCannotSelectAnEnabledButUnusedPack() = runBlocking<Unit> {
        assertTrue(chat.send("Summarize."))
        withTimeout(10_000) { arrived.await() }
        assertFalse(requests.single().tools.any { it.name == requestRead.name })
        release.complete(Unit)
        done("Done 2.")
        val denial = requests[1].messages.flatMap { it.toolResults }.single()
        assertTrue(denial.error)
        assertFalse("build.gradle.kts" in denial.content)
    }

    @Test fun reenableDoesNotRestoreAStaleSelection() = runBlocking<Unit> {
        val initial = chat.packChoices.value.single()
        val index = store.installed().single()
        store.disable(index, scope)
        store.enable(index, scope)
        assertFalse(chat.armPack(initial))
        chat.refreshSkillCatalog()
        val current = chat.packChoices.value.single()
        assertNotEquals(initial.ref.generation, current.ref.generation)
        assertTrue(chat.armPack(current))
        chat.setSessionModel(id, SessionModelSelection(config.id, "other-model"))
        assertFalse("A different model needs its own selection", chat.send("Summarize."))
        assertTrue(requests.isEmpty())
    }

    @Test fun pickedGuideDoesNotFollowAReplacementBeforeSend() = runBlocking<Unit> {
        val file = File(globalSkillsRoot(app.filesDir).apply { mkdirs() }, "guide.md")
        val first = "---\nname: guide\ndescription: Test guide.\n---\nFirst body."
        file.writeText(first)
        chat.refreshSkillCatalog()
        chat.pickSkill(chat.pickerSkills.value.single { it.name == "guide" })
        file.writeText(first.replace("First", "Another"))
        assertTrue(chat.send("/guide Review."))
        val end = withTimeout(10_000) { chat.uiState.first { !it.streaming && it.error != null } }
        assertTrue(end.error.orEmpty().contains("Choose it again"))
        assertTrue(requests.isEmpty())
    }

    @Test fun disablingAndRestoringAGuideRequiresANewSelection() = runBlocking<Unit> {
        val before = chat.pickerSkills.value.single { it.name == "review-diff" }
        chat.pickSkill(before)
        val preferences = SkillPreferenceStore(app)
        val key = preferences.key(before, null)
        assertTrue(preferences.save(key, SkillUse.Disabled))
        chat.refreshSkillCatalog()
        assertFalse(chat.pickerSkills.value.any { it.name == before.name })
        assertTrue(preferences.save(key, SkillUse.Manual))
        chat.refreshSkillCatalog()
        assertTrue(chat.send("/review-diff Review."))
        val end = withTimeout(10_000) { chat.uiState.first { !it.streaming && it.error != null } }
        assertTrue(end.error.orEmpty().contains("Choose it again"))
        assertTrue(requests.isEmpty())
    }

    @Test fun switchingChatsCannotMoveAReadOrQueueAnUnpinnedGuide() = runBlocking<Unit> {
        startSelected()
        assertFalse(chat.send("/review-diff Review."))
        chat.newSession()
        val other = withTimeout(10_000) {
            chat.uiState.first { it.ready && !it.projectLoading && it.currentSessionId != id && it.currentSessionId != null }
        }
        assertNull(chat.armedPack.value)
        assertTrue(other.messages.isEmpty())
        release.complete(Unit)
        withTimeout(12_000) { chat.runRegistry.activeRuns.first { id !in it } }
        assertEquals(2, requests.size)
        assertTrue(chat.uiState.value.messages.isEmpty())
        chat.resumeSession(id)
        withTimeout(12_000) {
            chat.uiState.first { it.currentSessionId == id && it.messages.any { row -> row.text == "Done 2." } }
        }
        assertTrue(requests.last().messages.flatMap { it.toolResults }.single().content.contains("build.gradle.kts"))
    }

    @Test fun stopBeforeAProjectReadHasNoLateFollowUp() = runBlocking<Unit> {
        startSelected()
        val before = docs.childQueries
        chat.stop()
        release.complete(Unit)
        withTimeout(10_000) { chat.runRegistry.activeRuns.first { id !in it } }
        assertEquals(1, requests.size)
        assertEquals(before, docs.childQueries)
        assertNull(chat.armedPack.value)
    }
}

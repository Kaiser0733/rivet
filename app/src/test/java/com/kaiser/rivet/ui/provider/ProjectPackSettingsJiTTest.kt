package com.kaiser.rivet.ui.provider

import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import com.kaiser.rivet.chat.ChatViewModel
import com.kaiser.rivet.chat.ProviderRuntimeResult
import com.kaiser.rivet.chat.ProviderRuntimeSource
import com.kaiser.rivet.local.ModelsViewModel
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.ui.RivetApp
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
@Config(sdk = [33], qualifiers = "w360dp-h720dp")
class ProjectPackSettingsJiTTest {
    @get:Rule val compose = createComposeRule()

    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun reset() = Dispatchers.resetMain()

    private fun await(label: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(label).performScrollTo().assertIsDisplayed() }.isSuccess
        }
    }

    private fun tap(label: String) {
        await(label)
        compose.onNodeWithText(label).performClick()
    }

    private fun inProject(test: (TestDocumentsProvider, PluginPackStore, String) -> Unit) {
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
            sessions.create(uri.toString())
            WorkspaceSelection(app).select(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        val requests = AtomicInteger()
        val chat = ChatViewModel(app, sessions, ProviderRuntimeSource { ProviderRuntimeResult.Failure("Offline") },
            { _, _ -> requests.incrementAndGet(); error("The native preview must not contact a provider") })
        val providers = ProvidersViewModel(app, SecretKeySpec(ByteArray(32), "AES"))
        val models = ModelsViewModel(app)
        val show = mutableStateOf(true)
        try {
            runBlocking { withTimeout(10_000) {
                chat.uiState.first { it.ready && !it.projectLoading && it.projectIdentity == uri.toString() }
            } }
            compose.setContent { if (show.value) RivetApp("test", chat, providers, models) }
            compose.onNodeWithContentDescription("Open sidebar").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Settings").performSemanticsAction(SemanticsActions.OnClick)
            tap("Plugins")
            await("No packs installed")
            val store = PluginPackStore(File(app.noBackupFilesDir, "plugin-packs-v1"))
            val scope = runBlocking {
                withTimeout(10_000) { chat.skillCatalog.first { it != null } }
                requireNotNull(chat.pluginProject()).stamp
            }
            test(docs, store, scope)
            assertEquals(0, requests.get())
            assertEquals(0, docs.createCalls)
        } finally {
            compose.runOnIdle { show.value = false }
            compose.waitForIdle()
            runBlocking {
                listOf(chat.viewModelScope, chat.runRegistry.scope, providers.viewModelScope, models.viewModelScope)
                    .forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }

    @Test fun sampleReadsTheCurrentProjectTwiceAndStaysDisabledAfterReopening() =
        inProject { docs, store, scope ->
            val openedFiles = AtomicInteger()
            docs.beforeOpenDocument = { _, _ -> openedFiles.incrementAndGet() }
            val before = docs.childQueries
            tap("Review sample")
            await("Example only · Fictional project")
            compose.onNode(hasText("Install", substring = true) and hasClickAction())
                .performScrollTo().assertIsEnabled().performTouchInput { click() }
            compose.waitUntil(10_000) { store.installed().size == 1 }
            assertNull(store.activation(store.installed().single(), scope))
            compose.waitUntil(10_000) {
                runCatching {
                    compose.onNodeWithText("Review pack").assertDoesNotExist()
                    compose.onNodeWithText("example.project-overview · 1.0.0", substring = true).assertExists()
                }.isSuccess
            }
            compose.onNodeWithText("Enable for this project").assertExists()
            compose.onNodeWithText("Example only · Fictional project").assertDoesNotExist()
            await("Disabled · No project access")
            compose.onNodeWithText("Try on this project").assertDoesNotExist()
            tap("Enable for this project")
            await("Try on this project")
            assertEquals("Only Try may list the project", before, docs.childQueries)
            tap("Try on this project")
            val first = """{"reads":[{"top_level":["README.md","build.gradle.kts"]},{"projection":"android","build_file":"build.gradle.kts"}]}"""
            await(first)
            assertTrue(docs.childQueries > before)
            val afterFirst = docs.childQueries
            docs.nodes.remove("README.md")
            tap("Try on this project")
            await("""{"reads":[{"top_level":["build.gradle.kts"]},{"projection":"android","build_file":"build.gradle.kts"}]}""")
            compose.onNodeWithText(first).assertDoesNotExist()
            assertTrue(docs.childQueries > afterFirst)
            assertEquals("The fixture needs only directory metadata", 0, openedFiles.get())
            tap("Disable for this project")
            await("Enable for this project")
            compose.onNodeWithText("Try on this project").assertDoesNotExist()
            compose.onNodeWithContentDescription("Back").performClick()
            tap("Plugins")
            tap("Project overview")
            await("Enable for this project")
            compose.onNodeWithText("Try on this project").assertDoesNotExist()
        }

    @Test fun disableDuringANativeReadDiscardsItEvenAfterReenable() =
        inProject { docs, store, scope ->
            val pack = store.reviewSample()
            store.install(pack)
            store.enable(pack.candidate.index, scope)
            compose.onNodeWithContentDescription("Back").performClick()
            tap("Plugins")
            tap("Project overview")
            await("Try on this project")
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            docs.afterChildQuery = {
                entered.countDown()
                release.await(15, TimeUnit.SECONDS)
                finished.countDown()
            }
            try {
                tap("Try on this project")
                compose.waitUntil(5_000) { entered.count == 0L }
                compose.onNodeWithText("Disable for this project").performScrollTo()
                    .assertIsEnabled().performClick()
                await("Enable for this project")
                assertNull(store.activation(pack.candidate.index, scope))
                tap("Enable for this project")
                await("Try on this project")
            } finally {
                release.countDown()
            }
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            compose.waitForIdle()
            compose.onNodeWithText("Project read complete · No model call").assertDoesNotExist()
            compose.onNodeWithText("top_level", substring = true).assertDoesNotExist()
        }
}

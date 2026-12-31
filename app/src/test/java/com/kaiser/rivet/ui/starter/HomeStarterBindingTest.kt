package com.kaiser.rivet.ui.starter

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.Looper
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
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
import com.kaiser.rivet.provider.TestResult
import com.kaiser.rivet.storage.CodingSessions
import com.kaiser.rivet.workspace.TestDocumentsProvider
import com.kaiser.rivet.workspace.WorkspaceSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HomeStarterBindingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aStarterCardInAnEmptyBoundFolderStartsWithoutOpeningThePicker() = startCard(existingFile = false)

    @Test fun aStarterCardInAPopulatedBoundFolderInstallsInASubfolder() = startCard(existingFile = true)

    private fun startCard(existingFile: Boolean) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val app: Application = RuntimeEnvironment.getApplication()
        val authority = "com.kaiser.rivet.starter-card-fixture"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val documents = Robolectric.buildContentProvider(TestDocumentsProvider::class.java).create(ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }).get()
        if (existingFile) {
            val existing = java.io.File.createTempFile("existing", ".txt", app.cacheDir).apply { writeText("Keep") }
            documents.nodes["existing"] = TestDocumentsProvider.Node("keep.txt", "root", false, existing)
        }
        val store = CodingSessions(app)
        runBlocking {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            WorkspaceSelection(app).select(tree, flags)
            store.create(tree.toString())
        }
        val config = ProviderConfig("test", ProviderType.OpenAi, "Test", "https://example.invalid/v1", "test-model")
        val provider = object : ProviderClient {
            override suspend fun listModels(): List<ModelInfo> = emptyList()
            override suspend fun testConnection() = TestResult(true, "ok")
            override suspend fun streamAgent(
                request: AgentRequest, onReasoning: (String) -> Unit, onDelta: (String) -> Unit,
            ): AgentResponse = AgentResponse(text = "Starter opened")
        }
        val vm = ChatViewModel(app, store, ProviderRuntimeSource { ProviderRuntimeResult.Ready(config, "key") },
            { _, _ -> provider })
        var pickerOpened = false
        val registry = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                              input: I, options: ActivityOptionsCompat?) {
                    pickerOpened = true
                }
            }
        }
        var mounted = false
        val visible = mutableStateOf(true)
        try {
            runBlocking { withTimeout(15_000) { vm.uiState.first { it.ready && !it.projectLoading } } }
            compose.setContent {
                if (visible.value) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                        HomeStarters(vm, enabled = true, error = null)
                    }
                }
            }
            mounted = true
            val card = "Build a voxel world"
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(card).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(card).performClick()
            compose.runOnIdle { assertFalse("the card opened a folder picker", pickerOpened) }
            compose.waitUntil(10_000) { vm.uiState.value.messages.any { it.text == "Starter opened" } }
            compose.runOnIdle { assertFalse("the card opened a folder picker", pickerOpened) }
            if (existingFile) {
                val starter = documents.nodes.entries.single { it.value.name == "voxel-world" }.key
                org.junit.Assert.assertTrue(documents.nodes.values.any { it.parent == starter && it.name == "index.html" })
                org.junit.Assert.assertEquals("Keep", documents.nodes.getValue("existing").bytes.readText())
            }
        } finally {
            if (mounted) {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
            }
            vm.viewModelScope.cancel()
            vm.runRegistry.scope.cancel()
            if (mounted) {
                compose.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
            }
            Dispatchers.resetMain()
        }
    }
}

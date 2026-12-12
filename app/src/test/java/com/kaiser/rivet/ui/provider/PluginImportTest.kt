package com.kaiser.rivet.ui.provider

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import com.kaiser.rivet.plugin.notebook
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.BaseCursor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PluginImportTest {
    @get:Rule val compose = createComposeRule()
    private val local = Uri.parse("content://com.android.providers.downloads.documents/document/42")
    private val app get() = RuntimeEnvironment.getApplication()
    private val opens = AtomicInteger()

    private fun document(uri: Uri, name: String, text: String) {
        val resolver = shadowOf(app.contentResolver)
        resolver.setCursor(uri, object : BaseCursor() {
            override fun moveToFirst() = true
            override fun getString(columnIndex: Int) = name
            override fun close() = Unit
        })
        resolver.registerInputStreamSupplier(uri) {
            opens.incrementAndGet()
            text.byteInputStream()
        }
    }

    private fun openSettings(uri: Uri) {
        val registry = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                              input: I, options: ActivityOptionsCompat?) {
                    val request = contract.createIntent(app, input)
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
                    assertTrue(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                PluginSettings()
            }
        }
        await("No packs installed")
        tap("Import local file")
    }

    private fun tap(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

    private fun await(text: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText(text).assertExists() }.isSuccess
        }
    }

    @Test fun selectedDocumentOpensOnceReviewDoesNotRenderOrRegisterBodies() {
        document(local, "notes.rivetpack.json", notebook)
        openSettings(local)
        await("Local file")
        compose.onNodeWithText("Private body", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Private reference", substring = true).assertDoesNotExist()
        compose.onNodeWithText("No project access until you enable this pack.").assertExists()
        tap("Install pack")
        await("Installed")
        tap("Done")
        await("lab.notebook · 1.2.0 · Disabled")
        assertEquals(1, opens.get())
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
    }

    @Test fun remoteProviderDoesNotGetOpened() {
        val uri = Uri.parse("content://cloud.example.invalid/document/42")
        document(uri, "notes.rivetpack.json", notebook)
        openSettings(uri)
        await("Choose a file from device storage or Downloads.")
        compose.onNodeWithText("No packs installed").assertExists()
        assertEquals(0, opens.get())
    }

    @Test fun notTheStandaloneArchivePicker() {
        document(local, "skills.zip", notebook)
        openSettings(local)
        await("Choose a .rivetpack.json file.")
        assertEquals(0, opens.get())
    }

    @Test fun badFileCannotEchoPrivateInputOrLeaveAReviewBehind() {
        document(local, "bad.rivetpack.json", notebook.replace("node", "Private invalid text"))
        openSettings(local)
        await("Unknown manifest projection.")
        compose.onNodeWithText("Private", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Install pack").assertDoesNotExist()
        compose.onNodeWithText("No packs installed").assertExists()
        assertEquals(1, opens.get())
    }
}

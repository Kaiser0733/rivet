package com.kaiser.rivet.ui.chat

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SecretStore
import com.kaiser.rivet.ui.provider.ProvidersViewModel
import java.io.File
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

internal class ComposerProviderFixture(app: Application, directory: File, config: ProviderConfig? = null) {
    private val job = SupervisorJob()
    private val key = SecretKeySpec(ByteArray(32), "AES")
    private val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
        directory.resolve("composer.preferences_pb")
    }
    private val store = ProviderStore(app, SecretStore(app, key), data)

    init {
        if (config != null) runBlocking {
            store.save(config)
            store.setActive(config.id)
        }
    }

    val model = ProvidersViewModel(app, key, store).apply {
        clientFactory = { _, _ -> error("The composer must use saved provider data") }
    }

    fun close() = runBlocking { job.cancelAndJoin() }
}

internal fun ComposeContentTestRule.waitForDisplayed(node: SemanticsNodeInteraction) {
    waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        node.isDisplayed()
    }
}

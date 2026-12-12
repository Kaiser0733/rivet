package com.kaiser.rivet.chat

import com.kaiser.rivet.plugin.PluginPackStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Candidate-only: repeat the parent wire fixture with the bundled sample installed and disabled. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BatchBDisabledPackWireTest {
    @Test fun installedDisabledPackDoesNotChangeOrdinaryRequests() {
        val root = File(RuntimeEnvironment.getApplication().noBackupFilesDir, "plugin-packs-v1")
        val store = PluginPackStore(root)
        val review = store.reviewSample()
        store.install(review)
        assertEquals(review.candidate.index, PluginPackStore(root).installed().single())
        checkOrdinaryRequests()
    }
}

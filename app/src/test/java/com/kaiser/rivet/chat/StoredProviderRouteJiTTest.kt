package com.kaiser.rivet.chat

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.storage.ProviderStore
import com.kaiser.rivet.storage.SessionModelSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StoredProviderRouteJiTTest {
    @Test fun missingSavedSelectionCannotResolveToTheUnrelatedActiveProvider() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val store = ProviderStore(app)
        val active = ProviderConfig("fixture-active", ProviderType.Local, "Fixture active",
            "local://", "fixture-new")
        store.save(active)
        store.setActive(active.id)
        val retired = SessionModelSelection("fixture-removed", "fixture-old")
        val source = StoredProviderRuntimeSource(app)

        // This proves provider selection only; no key, model weights, or API call.
        assertTrue("A revoked receiver cannot silently fall back", source.load(retired) is ProviderRuntimeResult.Failure)
        assertEquals("Keep the old identifier visible until the user picks a replacement",
            retired, source.restoreModel(retired))
        assertNull(source.attachmentConfig(retired))
        assertEquals(active, (source.load(null) as ProviderRuntimeResult.Ready).config)
        assertEquals(active, (source.load(SessionModelSelection(active.id, active.model))
            as ProviderRuntimeResult.Ready).config)
    }
}

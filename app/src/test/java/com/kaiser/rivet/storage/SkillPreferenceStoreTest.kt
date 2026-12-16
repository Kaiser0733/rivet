package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.SkillDiscovery
import com.kaiser.rivet.agent.revision
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SkillPreferenceStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun manualOnlyAndDisableSurviveReopenWithoutRestoringOldRevisions() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val discovery = SkillDiscovery(temp.newFolder())
        val manual = requireNotNull(discovery.lookup(null, "rivet-manual"))
        val prefs = SkillPreferenceStore(app)
        val key = prefs.key(manual, null)
        assertTrue(manual.modelInvocable)
        assertTrue(prefs.save(key, SkillUse.Manual))
        val edited = requireNotNull(SkillPreferenceStore(app).apply(manual, null))
        assertTrue(edited.userInvocable)
        assertFalse(edited.modelInvocable)
        assertTrue(prefs.save(key, SkillUse.Disabled))
        assertNull(SkillPreferenceStore(app).apply(manual, null))
        assertTrue(prefs.save(key, SkillUse.Available))
        val restored = requireNotNull(SkillPreferenceStore(app).apply(manual, null))
        assertTrue(restored.modelInvocable)
        assertNotEquals(manual.revision(), restored.revision())
    }
}

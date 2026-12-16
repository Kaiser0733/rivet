package com.kaiser.rivet.storage

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PresetOnlyUpgradeJiTTest {
    @Test fun savedGlobalTextBecomesOptInAndNeverSeedsNewOrReplacementChats() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication()
        val text = "  Keep these spaces.\nSecond line.  "
        val prior = UserPromptChoice.edited(UserPromptMode.Custom, text)
        val job = SupervisorJob()
        try {
            val old = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                app.preferencesDataStoreFile("user-prompt")
            }
            old.edit { it[stringPreferencesKey("default-choice")] = prior.encoded() }
        } finally { job.cancelAndJoin() }

        val sessions = CodingSessions(app)
        val id = checkNotNull(sessions.create(null).id)
        assertEquals(UserPromptChoice.Defaults, sessions.userPrompt(id))
        assertEquals(PromptPresetSession(null, locked = false), sessions.promptPresetSession(id))
        val library = PromptPresetStore(app)
        val imported = library.custom.first().single { it.prefix == text }
        assertTrue(sessions.selectPromptPreset(id, imported))
        assertEquals(text, sessions.userPrompt(id).text)
        sessions.lockPromptPresetForRequest(id, imported.choice())
        library.remove(imported.id, imported.revision())
        assertTrue(PromptPresetStore(app).custom.first().none { it.prefix == text })
        assertEquals(imported.choice(), CodingSessions(app).userPrompt(id))
        val next = checkNotNull(sessions.delete(id).id)
        assertEquals(UserPromptChoice.Defaults, sessions.userPrompt(next))
    }
}

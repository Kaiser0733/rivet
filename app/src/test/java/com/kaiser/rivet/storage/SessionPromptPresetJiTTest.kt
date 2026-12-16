package com.kaiser.rivet.storage

import android.database.sqlite.SQLiteDatabase
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.PRESET_SELECTED_KIND
import com.kaiser.rivet.agent.modelMessages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionPromptPresetJiTTest {
    private val app = RuntimeEnvironment.getApplication()
    private val custom by lazy {
        val suffix = java.util.UUID.randomUUID().toString().take(8)
        PromptPreset.custom(null, "Apricots $suffix", "Examples", "Use apricot examples.", "Keep the final line short.")
    }

    @Test fun oldChatStaysDefaultAndKeepsExplicitLegacyApply() = runBlocking<Unit> {
        val store = CodingSessions(app)
        val id = checkNotNull(store.load().id)
        val before = listOf(AgentMessage.user("A previous request."), AgentMessage.assistant("Prior answer."))
        store.save(before, false, id)
        assertEquals(PromptPresetSession(null, locked = true), store.promptPresetSession(id))
        assertFalse(store.selectPromptPreset(id, custom))
        assertEquals(UserPromptChoice.Defaults, store.userPrompt(id))
        val explicit = UserPromptChoice.edited(UserPromptMode.Custom, "Legacy settings choice.")
        store.setUserPrompt(id, explicit)
        assertEquals(explicit, store.userPrompt(id))
        assertEquals(before, store.load(id).messages)
        assertEquals(0, selectedEvents(id))
    }

    @Test fun leaseOfFirstSendAndEditorCannotBothWinWithDifferentRevisions() = runBlocking<Unit> {
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        val changed = BuiltInPrompts.entries.last()
        assertTrue(store.selectPromptPreset(id, custom))
        val expected = store.promptForAdmission(id).choice
        val go = CompletableDeferred<Unit>()
        val chooser = async(Dispatchers.Default) { go.await(); store.selectPromptPreset(id, changed) }
        val sender = async(Dispatchers.Default) {
            go.await()
            runCatching { store.lockPromptPresetForRequest(id, expected) }.isSuccess
        }
        go.complete(Unit)
        val lockedFirst = sender.await()
        if (lockedFirst) {
            assertFalse(chooser.await())
            assertEquals(expected, store.userPrompt(id))
        } else {
            assertTrue(chooser.await())
            assertFalse(store.promptPresetSession(id).locked)
            store.lockPromptPresetForRequest(id, changed.choice())
        }
        assertFalse(store.selectPromptPreset(id, null))
        assertEquals(if (lockedFirst) 1 else 2, selectedEvents(id))
    }

    @Test fun editingAndDeletingLibraryEntryNeverChangeTheFrozenWireOrReopenChoice() = runBlocking<Unit> {
        val store = CodingSessions(app)
        val library = PromptPresetStore(app)
        val global = UserPromptChoice.edited(UserPromptMode.Custom, "This is the global persona.")
        val defaults = UserPromptStore(app)
        val priorDefault = defaults.choice.first()
        val id = try {
            defaults.save(global)
            checkNotNull(store.create(null).id)
        } finally { defaults.save(priorDefault) }
        library.save(custom, null)
        assertEquals(global, store.userPrompt(id))
        assertTrue(store.selectPromptPreset(id, custom))
        val choice = store.promptForAdmission(id).choice
        assertTrue(store.selectPromptPreset(id, custom))
        assertEquals(1, selectedEvents(id))
        assertEquals(custom.choice(), choice)
        assertFalse(runCatching { store.setUserPrompt(id, global) }.isSuccess)
        store.lockPromptPresetForRequest(id, choice)
        store.lockPromptPresetForRequest(id, choice)
        val changed = PromptPreset.custom(custom.id, custom.name, "", "Different body.", "")
        library.save(changed, custom.revision())
        val next = checkNotNull(store.create(null).id)
        assertTrue(store.selectPromptPreset(next, library.custom.first().single { it.id == custom.id }))
        assertEquals(changed.choice(), store.userPrompt(next))
        library.remove(changed.id, changed.revision())
        assertTrue(library.custom.first().none { it.id == custom.id })
        val transcript = listOf(AgentMessage.user("Fixture"), AgentMessage.assistant("Answer"))
        store.save(transcript, false, id)
        val reopened = CodingSessions(app)
        assertEquals(choice, reopened.userPrompt(id))
        assertEquals(PromptPresetSession(custom, locked = true), reopened.promptPresetSession(id))
        assertEquals(transcript, modelMessages(reopened.load(id).messages))
        assertEquals(1, selectedEvents(id))
    }

    @Test fun staleCustomPickCannotAdoptADeletedOrRevisedDraft() = runBlocking<Unit> {
        val library = PromptPresetStore(app)
        library.save(custom, null)
        assertTrue(library.withCurrent(custom) { true })
        val changed = PromptPreset.custom(custom.id, custom.name, "", "Updated examples.", "")
        library.save(changed, custom.revision())
        var wrote = false
        assertTrue(runCatching { library.withCurrent(custom) { wrote = true } }.isFailure)
        library.remove(changed.id, changed.revision())
        assertTrue(runCatching { library.withCurrent(changed) { wrote = true } }.isFailure)
        assertFalse(wrote)
    }

    @Test fun reservedAndEquivalentCustomNamesAreRejectedWithoutReplacingRows() = runBlocking<Unit> {
        val library = PromptPresetStore(app)
        assertTrue(runCatching { library.save(PromptPreset.custom(null, "ＳＴＡＮＤＡＲＤ", "", "Fixture", ""), null) }.isFailure)
        library.save(custom, null)
        try {
            assertTrue(runCatching {
                library.save(PromptPreset.custom(null, " ${custom.name.uppercase(java.util.Locale.ROOT)} ", "", "Fixture", ""), null)
            }.isFailure)
            assertEquals(listOf(custom), library.custom.first().filter { it.id == custom.id })
        } finally { library.remove(custom.id, custom.revision()) }
    }

    private fun selectedEvents(id: String): Int =
        SQLiteDatabase.openDatabase(app.getDatabasePath("coding-sessions.db").absolutePath, null,
            SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT payload FROM events WHERE session_id=?", arrayOf(id)).use { cursor ->
                var count = 0
                while (cursor.moveToNext()) if (PRESET_SELECTED_KIND in cursor.getString(0)) count++
                count
            }
        }
}

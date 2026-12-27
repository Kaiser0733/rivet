package com.kaiser.rivet.storage

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UserPromptStoreTest {
    @Test fun prePresetSessionsRetainTheirSharedLegacySnapshots() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val sessions = CodingSessions(app)
        val first = checkNotNull(sessions.create(null).id)
        val second = checkNotNull(sessions.create(null).id)
        val blank = checkNotNull(sessions.create(null).id)
        val custom = UserPromptChoice.edited(UserPromptMode.Custom, "Use  two spaces.\nUse apricots. ")
        SQLiteDatabase.openDatabase(app.getDatabasePath("coding-sessions.db").absolutePath, null,
            SQLiteDatabase.OPEN_READWRITE).use { db ->
            for ((id, choice) in listOf(first to custom, second to custom, blank to UserPromptChoice.Blank)) {
                val put = "INSERT OR REPLACE INTO metadata(key,value) VALUES(?,?)"
                db.execSQL(put, arrayOf("user-prompt-session/$id", choice.revision()))
                db.execSQL(put, arrayOf("user-prompt-revision/${choice.revision()}", choice.encoded()))
            }
        }
        assertNotEquals(custom.revision(), UserPromptChoice.Blank.revision())
        assertEquals(UserPromptChoice.Blank, CodingSessions(app).userPrompt(blank))
        assertEquals(custom, CodingSessions(app).userPrompt(first))
        sessions.lockPromptPresetForRequest(first, custom)
        sessions.delete(second)
        val reopened = CodingSessions(app)
        assertEquals(custom, reopened.userPrompt(first))
        assertEquals(PromptPresetSession(null, locked = true), reopened.promptPresetSession(first))
        assertEquals(false, reopened.selectPromptPreset(first, null))
    }

    @Test fun editorKeepsExactTextAndRejectsUnsupportedInput() {
        assertEquals(UserPromptChoice.Blank, UserPromptChoice.edited(UserPromptMode.Custom, ""))
        val text = " use \nspaces 🙂  "
        assertEquals(text, UserPromptChoice.decode(
            UserPromptChoice.edited(UserPromptMode.Custom, text).encoded()).text)
        for (bad in listOf("Bad \u0000", "\uD800")) {
            assertTrue(runCatching { UserPromptChoice.edited(UserPromptMode.Custom, bad) }.isFailure)
        }
        val long = (1..500).joinToString("\n") { "Persona line $it" }
        assertEquals(long, UserPromptChoice.decode(
            UserPromptChoice.edited(UserPromptMode.Custom, long).encoded()).text)
    }
}

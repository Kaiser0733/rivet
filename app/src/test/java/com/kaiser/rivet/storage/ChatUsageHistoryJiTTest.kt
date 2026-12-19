package com.kaiser.rivet.storage

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ChatUsageHistoryJiTTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun oldStore() {
        val file = app.getDatabasePath("coding-sessions.db")
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT NOT NULL, workspace_id TEXT, " +
                "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0, " +
                "summary TEXT NOT NULL DEFAULT '', active_generation INTEGER NOT NULL DEFAULT 0, " +
                "pinned INTEGER NOT NULL DEFAULT 0, provider_id TEXT, model_id TEXT)")
            db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE usage (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, turn_id TEXT NOT NULL, " +
                "provider_id TEXT NOT NULL, model TEXT NOT NULL, source TEXT NOT NULL, input_tokens INTEGER, " +
                "output_tokens INTEGER, cache_read_tokens INTEGER, reasoning_tokens INTEGER, total_tokens INTEGER, " +
                "created_at INTEGER NOT NULL, base_count INTEGER NOT NULL DEFAULT 0, base_last_hash TEXT, " +
                "system_hash TEXT, active_generation INTEGER NOT NULL DEFAULT 0, cache_creation_tokens INTEGER, " +
                "context_input_tokens INTEGER, base_prefix_hash TEXT, base_estimated_tokens INTEGER)")
            db.execSQL("CREATE INDEX usage_session_id ON usage(session_id,id)")
            db.execSQL("INSERT INTO metadata VALUES('legacy_migrated','1')")
            for (id in listOf("gemini", "gemini-tools", "cold-anthropic", "cold-openai")) {
                db.execSQL("INSERT INTO sessions(id,title,created_at,updated_at) VALUES(?,?,100,200)", arrayOf(id, id))
            }
            db.execSQL("INSERT INTO usage(session_id,turn_id,provider_id,model,source,input_tokens,output_tokens," +
                "cache_read_tokens,reasoning_tokens,total_tokens,context_input_tokens,cache_creation_tokens,created_at) VALUES" +
                "('gemini','old','one','model','reported',100,20,80,12,132,100,NULL,101)," +
                "('gemini-tools','old','one','model','reported',100,20,80,12,139,100,NULL,102)," +
                "('cold-anthropic','old','one','model','reported',100,20,0,0,NULL,100,0,103)," +
                "('cold-openai','old','one','model','reported',100,20,0,0,NULL,100,NULL,104)")
            db.version = 11
        }
    }

    @Test fun oldGeminiThinkingRowsKeepTheirRecordedCacheRatio() = runBlocking {
        oldStore()
        val store = CodingSessions(app)
        assertEquals(ChatCacheReading(80, recordedOnly = true), store.cacheReading("gemini").first())
        assertNull("tool input is not proven zero in an old row", store.cacheReading("gemini-tools").first())
    }

    @Test fun oldColdRowsWithoutTotalShowRecordedZeroNotMissing() = runBlocking {
        oldStore()
        val store = CodingSessions(app)
        assertEquals(ChatCacheReading(0, recordedOnly = true), store.cacheReading("cold-anthropic").first())
        assertEquals(ChatCacheReading(0, recordedOnly = true), store.cacheReading("cold-openai").first())
    }
}

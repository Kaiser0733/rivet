package com.kaiser.rivet.storage

import android.database.sqlite.SQLiteDatabase
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.ProviderType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ChatUsageHistoryTest {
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
            for (id in listOf("old", "unrecorded", "other")) {
                db.execSQL("INSERT INTO sessions(id,title,created_at,updated_at) VALUES(?,?,100,200)", arrayOf(id, id))
            }
            db.execSQL("INSERT INTO usage(session_id,turn_id,provider_id,model,source,input_tokens,output_tokens," +
                "cache_read_tokens,total_tokens,context_input_tokens,created_at) VALUES" +
                "('old','original','one','model','reported',1200,40,900,1240,1200,101)," +
                "('old','original','one','model','reported',800,20,500,820,800,102)," +
                "('other','original','one','model','reported',9000,70,0,9070,9000,103)")
            db.version = 11
        }
    }

    @Test fun authenticV11RowsAreReadWithoutCopyingAndNewUsageSurvivesReopen() = runBlocking {
        oldStore()
        val first = CodingSessions(app)
        val old = checkNotNull(first.chatUsage("old").first())
        assertEquals(TokenCounts(2000, 60, 1400, null), old.totals)
        assertEquals(old.totals, old.lastTurn)
        assertTrue(old.earlierUsageMissing)
        assertEquals(ChatCacheReading(70, recordedOnly = true), first.cacheReading("old").first())
        assertNull(first.beginCacheAttempt("old"))
        first.recordUsage("old", "new", "one", "model", AgentUsage(400, 5, 300, cacheCreationTokens = 40),
            emptyList(), "", providerType = ProviderType.OpenAi)
        val reopened = CodingSessions(app)
        val next = checkNotNull(reopened.chatUsage("old").first())
        assertEquals(TokenCounts(400, 5, 300, 40), next.lastTurn)
        assertEquals(TokenCounts(2400, 65, 1700, 40), next.totals)
        assertEquals(ChatCacheReading(70, recordedOnly = true), reopened.cacheReading("old").first())
        assertFalse(next.providerUsageMissing)
        assertEquals(ChatCacheReading(0, recordedOnly = true), reopened.cacheReading("other").first())
        assertNull(reopened.cacheCoverage("old")?.readInputPair)
    }

    @Test fun oldChatWithNoUsageStartsWithoutZerosAndKeepsFutureEvidence() = runBlocking {
        oldStore()
        val first = CodingSessions(app)
        val missing = checkNotNull(first.chatUsage("unrecorded").first())
        assertEquals(TokenCounts(), missing.totals)
        assertTrue(missing.earlierUsageMissing)
        assertNull(first.cacheReading("unrecorded").first())
        first.recordUsage("unrecorded", "turn", "one", "model", AgentUsage(outputTokens = 16),
            emptyList(), "", providerType = ProviderType.OpenAi)
        val reopened = CodingSessions(app)
        assertEquals(TokenCounts(output = 16), reopened.chatUsage("unrecorded").first()?.lastTurn)
        assertNull(reopened.cacheReading("unrecorded").first())
    }

    @Test fun helperRowsAreIncludedOnceInTotalsButDoNotReplaceLastTurn() = runBlocking {
        oldStore()
        val store = CodingSessions(app)
        for (scope in listOf("title-", "compaction-", "archive-", "worker-")) {
            store.recordUsage("old", scope + "helper", "one", "model", AgentUsage(10, 2),
                emptyList(), "", providerType = ProviderType.OpenAi)
        }
        val history = checkNotNull(store.chatUsage("old").first())
        assertEquals(TokenCounts(2040, 68, 1400, null), history.totals)
        assertEquals(TokenCounts(2000, 60, 1400, null), history.lastTurn)
        assertTrue(history.providerUsageMissing)
        assertEquals(ChatCacheReading(70, recordedOnly = true), store.cacheReading("old").first())
    }

    @Test fun reportedPairsUseProviderInputSemanticsAndNeverFillGeminiToolsOrMissingWrite() = runBlocking {
        oldStore()
        val store = CodingSessions(app)
        store.recordUsage("unrecorded", "anthropic", "one", "model",
            AgentUsage(20, 5, 50, cacheCreationTokens = 30), emptyList(), "", providerType = ProviderType.Anthropic)
        store.recordUsage("unrecorded", "gemini-tools", "two", "model",
            AgentUsage(100, 5, 99, reasoningTokens = 10, totalTokens = 118), emptyList(), "", providerType = ProviderType.Gemini)
        store.recordUsage("unrecorded", "anthropic-partial", "one", "model",
            AgentUsage(25, 5, 24), emptyList(), "", providerType = ProviderType.Anthropic)
        assertEquals(ChatCacheReading(50, recordedOnly = true), store.cacheReading("unrecorded").first())
        assertEquals(TokenCounts(145, 15, 173, 30), store.chatUsage("unrecorded").first()?.totals)
    }
}

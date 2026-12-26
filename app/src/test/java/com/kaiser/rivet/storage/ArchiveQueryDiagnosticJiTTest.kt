package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ArchiveQueryDiagnosticJiTTest {
    @Test fun rawArchiveMatches() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        val id = store.create(null).id!!
        store.save(listOf(AgentMessage.user("Amber scored 17."),
            AgentMessage.assistant("Earlier result noted."),
            AgentMessage.user("Azure scored 31.")), false)
        store.hasArchiveHistory(id, false)
        store.withAlarmDatabase { db ->
            val queries = listOf(
                "body MATCH ?" to "\"amber\"",
                "archive_fts MATCH ?" to "\"amber\"",
                "archive_fts MATCH ?" to "body:amber",
                "archive_fts MATCH ?" to "session_id:$id",
                "archive_fts MATCH ?" to "body:amber session_id:$id",
                "archive_fts MATCH ?" to "\"amber\" session_id:$id"
            )
            for ((where, arg) in queries) {
                val count = db.rawQuery("SELECT count(*) FROM archive_fts WHERE $where", arrayOf(arg)).use {
                    it.moveToFirst(); it.getInt(0)
                }
                println("FTSDBG|$where|$arg|$count")
            }
            db.rawQuery("SELECT session_id,source,source_id,turn,body FROM archive_fts", null).use { cursor ->
                while (cursor.moveToNext()) {
                    println("FTSROW|${cursor.getString(0)}|${cursor.getString(1)}|" +
                        "${cursor.getString(2)}|${cursor.getString(3)}|${cursor.getString(4)}")
                }
            }
        }
        val hits = store.searchArchive(id, listOf("Amber"))
        println("FTSHITS|${hits.size}|${hits.firstOrNull()?.source}")
    }
}

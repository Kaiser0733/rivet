package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ArchiveSessionFilterJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun archiveLookupDoesNotScaleWithOtherChats() = runBlocking<Unit> {
        val sessions = CodingSessions(app)
        val target = checkNotNull(sessions.create(null).id)
        sessions.save(listOf(
            AgentMessage.user("common topic needle in the target chat " + "q".repeat(200)),
            AgentMessage.assistant("common answer " + "r".repeat(200)),
        ), false, target)
        sessions.hasArchiveHistory(target, excludeLastUser = false)

        suspend fun seedNoise(from: Int, count: Int) {
            sessions.withAlarmDatabase { db ->
                val statement = db.compileStatement(
                    "INSERT INTO archive_fts(session_id,source,source_id,turn,happened_at,body) VALUES(?,?,?,?,?,?)")
                for (index in from until from + count) {
                    statement.clearBindings()
                    statement.bindString(1, "noise-session-${index % 40}")
                    statement.bindString(2, "Rivet")
                    statement.bindLong(3, index.toLong() + 1)
                    statement.bindLong(4, index.toLong())
                    statement.bindLong(5, index.toLong())
                    statement.bindString(6, "common topic noise body $index " + "n".repeat(200))
                    statement.executeInsert()
                }
            }
        }

        suspend fun searchTime(): Long {
            repeat(2) { sessions.searchArchive(target, listOf("common")) }
            val samples = LongArray(5)
            repeat(5) { index ->
                val start = System.nanoTime()
                sessions.searchArchive(target, listOf("common"))
                samples[index] = System.nanoTime() - start
            }
            return samples.sorted()[2]
        }

        suspend fun historyTime(): Long {
            repeat(2) { sessions.hasArchiveHistory(target, excludeLastUser = false) }
            val samples = LongArray(5)
            repeat(5) { index ->
                val start = System.nanoTime()
                sessions.hasArchiveHistory(target, excludeLastUser = false)
                samples[index] = System.nanoTime() - start
            }
            return samples.sorted()[2]
        }

        seedNoise(0, 4_000)
        val smallSearch = searchTime()
        assertTrue(sessions.searchArchive(target, listOf("common")).isNotEmpty())
        val smallHistory = historyTime()
        seedNoise(4_000, 12_000)
        val largeSearch = searchTime()
        val largeHistory = historyTime()
        println("PERF|archive.session_scale_ns|search4k=$smallSearch|search16k=$largeSearch" +
            "|history4k=$smallHistory|history16k=$largeHistory")
        assertTrue("Archive search grew with unrelated chats: $smallSearch -> $largeSearch",
            largeSearch <= smallSearch * 2)
        assertTrue("Archive history check grew with unrelated chats: $smallHistory -> $largeHistory",
            largeHistory <= smallHistory * 2)
    }
}

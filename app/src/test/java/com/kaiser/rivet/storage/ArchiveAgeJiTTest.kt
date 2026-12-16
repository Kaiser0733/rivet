package com.kaiser.rivet.storage

import com.kaiser.rivet.agent.AgentMessage
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ArchiveAgeJiTTest {
    @Test fun pinsAndEachNeighborKeepTheirOwnTimeAfterReopen() = runBlocking {
        val app: android.app.Application = RuntimeEnvironment.getApplication()
        val store = CodingSessions(app)
        store.load()
        val id = store.create(null).id!!
        store.save(listOf(AgentMessage.user("Amber scored 17."), AgentMessage.assistant("Earlier result noted."),
            AgentMessage.user("Azure scored 31.")), false)
        val hit = store.searchArchive(id, listOf("Amber")).first()
        assertTrue(hit.nearby.any { "Azure" in it && "recorded " in it })
        assertTrue(hit.nearby.all { "recorded " in it })
        store.pinArchive(id, listOf(hit))
        val pin = CodingSessions(app).archiveTail(id)
        assertTrue("not current" in pin && "Amber" in pin)
        assertTrue("recorded ${Instant.ofEpochMilli(hit.atMillis)}" in pin)
    }
}

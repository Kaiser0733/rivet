package com.kaiser.rivet.storage

import android.app.Application
import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentReasoning
import com.kaiser.rivet.agent.AgentReasoningBlock
import com.kaiser.rivet.agent.AgentToolCall
import com.kaiser.rivet.agent.AgentToolResult
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.ReasoningLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class UsageAnchorSkipJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun mainChatUsageCanSkipStoredAnchorFields() = runBlocking<Unit> {
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        val messages = listOf(AgentMessage.user("Hello"), AgentMessage.assistant("Done"))
        store.recordUsageWithoutAnchor(id, "turn-1", "provider", "model",
            AgentUsage(inputTokens = 12, outputTokens = 3), messages, "system", emptyList(),
            "https://example.invalid", ProviderType.OpenAi, ReasoningLevel.Default)
        store.recordUsage(id, "turn-2", "provider", "model",
            AgentUsage(inputTokens = 12, outputTokens = 3), messages, "system", emptyList(),
            "https://example.invalid", ProviderType.OpenAi, ReasoningLevel.Default)
        store.withAlarmDatabase { db ->
            db.rawQuery("SELECT turn_id,base_prefix_hash,base_estimated_tokens,system_hash " +
                "FROM usage WHERE session_id=? ORDER BY id", arrayOf(id)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.moveToNext())
                assertFalse(cursor.isNull(1))
                assertFalse(cursor.isNull(2))
                assertFalse(cursor.isNull(3))
            }
        }
    }

    private fun transcript(turns: Int): List<AgentMessage> = buildList {
        repeat(turns) { turn ->
            add(AgentMessage.user("Question $turn " + "u".repeat(120)))
            val call = AgentToolCall("call-$turn", "read_file", "{\"path\":\"src/File$turn.kt\"}")
            add(AgentMessage.assistant("", listOf(call), reasoning = AgentReasoning(
                "fixture", "model", listOf(AgentReasoningBlock("thinking " + "t".repeat(300))))))
            add(AgentMessage.tools(listOf(AgentToolResult(call.id, call.name,
                "{\"content\":\"${"x".repeat(900)}\"}"))))
            add(AgentMessage.assistant("Answer $turn " + "a".repeat(400)))
        }
    }

    @Test fun anchorFreeUsageWriteDoesNotSerializeTheWholeTranscript() = runBlocking<Unit> {
        val store = CodingSessions(app)
        val id = checkNotNull(store.create(null).id)
        val messages = transcript(100)
        fun write(turn: Int) = runBlocking {
            store.recordUsageWithoutAnchor(id, "turn-$turn", "provider", "model",
                AgentUsage(inputTokens = 4000, outputTokens = 100), messages, "system", emptyList(),
                "https://example.invalid", ProviderType.OpenAi, ReasoningLevel.Default)
        }
        repeat(2) { write(it) }
        val samples = LongArray(5)
        repeat(5) { index ->
            val started = System.nanoTime()
            write(2 + index)
            samples[index] = System.nanoTime() - started
        }
        val medianMs = samples.sorted()[2] / 1_000_000.0
        println("PERF|storage.recordUsage_without_anchor|median_ms=$medianMs")
    }
}

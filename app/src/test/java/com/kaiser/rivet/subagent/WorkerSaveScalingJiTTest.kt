package com.kaiser.rivet.subagent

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
class WorkerSaveScalingJiTTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun worker(id: String) = WorkerRecord(
        id = id, runId = "run-$id", parentSessionId = "session", workspaceId = null,
        job = "Fixture", brief = "Fixture", configId = "cfg", model = "model",
        modelLabel = "Fixture model",
    )

    @Test fun appendingOneWorkerMessageDoesNotDecodeTheWholeTranscript() = runBlocking<Unit> {
        val store = WorkerSessionStore(app)
        suspend fun seed(id: String, count: Int): MutableList<AgentMessage> {
            store.saveWorker(worker(id))
            val messages = buildList {
                repeat(count) { index ->
                    add(AgentMessage.user("Worker question $index " + "w".repeat(120)))
                    add(AgentMessage.assistant("Worker answer $index " + "a".repeat(500)))
                }
            }.toMutableList()
            store.saveMessages(id, messages, interrupted = true)
            return messages
        }
        suspend fun appendTime(id: String, messages: MutableList<AgentMessage>, rounds: Int = 5): Long {
            repeat(2) {
                messages += AgentMessage.assistant("warmup " + "w".repeat(300))
                store.saveMessages(id, messages, interrupted = true)
            }
            val samples = LongArray(rounds)
            for (round in 0 until rounds) {
                messages += AgentMessage.assistant((if (id == "worker-small") "next small " else "next large ") + "f".repeat(300))
                val start = System.nanoTime()
                store.saveMessages(id, messages, interrupted = true)
                samples[round] = System.nanoTime() - start
            }
            return samples.median()
        }
        val small = seed("worker-small", 100)
        val large = seed("worker-large", 800)
        val smallTime = appendTime("worker-small", small)
        val largeTime = appendTime("worker-large", large)
        println("PERF|worker.append_median_ns|small=$smallTime|large=$largeTime")
        assertTrue("Worker append scaled with the stored transcript: $smallTime -> $largeTime",
            largeTime <= smallTime * 5 / 2)
    }

    private fun LongArray.median(): Long = sorted()[size / 2]
}

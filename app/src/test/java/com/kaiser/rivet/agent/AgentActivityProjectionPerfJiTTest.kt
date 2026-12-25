package com.kaiser.rivet.agent

import org.junit.Assert.assertTrue
import org.junit.Test

class AgentActivityProjectionPerfJiTTest {
    private fun toolBatch(calls: Int): Pair<List<AgentMessage>, List<AgentToolCall>> {
        val list = (0 until calls).map { index ->
            AgentToolCall("batch-$index-$calls", "read_file", "{\"path\":\"src/File$index.kt\"}")
        }
        val messages = listOf(
            AgentMessage.user("Inspect these files"),
            AgentMessage.assistant("", list),
            AgentMessage.tools(list.map { call ->
                AgentToolResult(call.id, call.name,
                    "{\"path\":\"src/File.kt\",\"content\":\"${"x".repeat(600)}\"}")
            }),
        )
        return messages to list
    }

    private fun allocated(block: () -> Unit): Long = runCatching {
        val bean = Class.forName("java.lang.management.ManagementFactory")
            .getMethod("getThreadMXBean").invoke(null)
        val beanType = Class.forName("com.sun.management.ThreadMXBean")
        val method = beanType.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        val before = method.invoke(bean, Thread.currentThread().id) as Long
        block()
        (method.invoke(bean, Thread.currentThread().id) as Long) - before
    }.getOrDefault(-1L)

    private fun lifecycle(calls: Int) {
        val (messages, batch) = toolBatch(calls)
        val projection = AgentActivityProjection()
        val live = ArrayList<AgentToolLifecycle>()
        projection.forEachItem(messages, emptyList(), emptyList()) { _, _ -> }
        for (call in batch) {
            val key = AgentToolLifecycle.keyFor(call.id)
            for (stage in listOf(AgentToolLifecycleStage.Started, AgentToolLifecycleStage.Completed)) {
                live.removeAll { it.correlationKey == key }
                live += AgentToolLifecycle(key, stage)
                projection.forEachItem(messages, live, emptyList()) { _, _ -> }
            }
        }
    }

    @Test fun lifecycleUpdatesDoNotReparseTheWholeParallelBatch() {
        repeat(2) { lifecycle(32) }
        val bytes = allocated { lifecycle(32) }
        println("PERF|chat.activity_lifecycle_alloc|bytes32=$bytes")
        if (bytes >= 0) {
            assertTrue("Lifecycle updates allocated $bytes bytes for a 32-call batch",
                bytes < 20_000_000)
        }
    }
}

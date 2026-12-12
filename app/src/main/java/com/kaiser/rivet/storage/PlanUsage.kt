package com.kaiser.rivet.storage

import com.kaiser.rivet.provider.PlanReceipt
import com.kaiser.rivet.provider.PlanTerminal
import com.kaiser.rivet.provider.RequestPurpose
import kotlinx.serialization.Serializable

// Independent of successful-response rows: a rejection must not become a context anchor or a chat turn.
@Serializable
data class PlanUsage(
    val posts: Long = 0,
    val accepted: Long = 0,
    val rejected: Long = 0,
    val retries: Long = 0,
    val completed: Long = 0,
    val failed: Long = 0,
    val incomplete: Long = 0,
    val archive: Long = 0,
    val summary: Long = 0,
    val worker: Long = 0,
    val input: Count = Count(),
    val output: Count = Count(),
    val read: Count = Count(),
    val written: Count = Count(),
    val reasoning: Count = Count(),
    val total: Count = Count(),
) {
    @Serializable
    data class Count(val sum: Long = 0, val reported: Long = 0) {
        operator fun plus(value: Long?): Count =
            if (value == null || value < 0 || Long.MAX_VALUE - sum < value) this
            else Count(sum + value, reported + 1)
    }

    internal fun add(receipt: PlanReceipt, fromWorker: Boolean): PlanUsage {
        val usage = receipt.usage
        return copy(
            posts = posts + receipt.posts,
            accepted = accepted + receipt.accepted,
            rejected = rejected + receipt.rejected,
            retries = retries + receipt.retries,
            completed = completed + if (receipt.terminal == PlanTerminal.Completed) 1 else 0,
            failed = failed + if (receipt.terminal == PlanTerminal.Failed) 1 else 0,
            incomplete = incomplete + if (receipt.terminal == PlanTerminal.Incomplete) 1 else 0,
            archive = archive + if (receipt.purpose == RequestPurpose.Archive) receipt.posts else 0,
            summary = summary + if (receipt.purpose == RequestPurpose.Compaction) receipt.posts else 0,
            worker = worker + if (fromWorker) receipt.posts else 0,
            input = input + usage?.inputTokens,
            output = output + usage?.outputTokens,
            read = read + usage?.cacheReadTokens,
            written = written + usage?.cacheCreationTokens,
            reasoning = reasoning + usage?.reasoningTokens,
            total = total + usage?.totalTokens,
        )
    }

    fun diagnostics() = buildString {
        appendLine("ChatGPT Plan transport since update. Counts overlap the saved responses below.")
        appendLine("Plan POSTs: $posts")
        appendLine("HTTP accepted: $accepted · HTTP rejected: $rejected · No status: " + (posts - accepted - rejected))
        appendLine("Retries: $retries · Archive: $archive · Compaction: $summary · From workers: $worker")
        appendLine("Completed: $completed · Failed: $failed · Incomplete: $incomplete")
        appendLine("No terminal receipt: " + (posts - completed - failed - incomplete))
        fun line(label: String, count: Count) {
            append("$label reported: " + count.reported + "/$posts")
            if (count.reported != 0L) append(" · " + count.sum + " tokens")
            appendLine()
        }
        line("Inputs", input)
        line("Outputs", output)
        line("Cache reads", read)
        line("Cache writes", written)
        line("Reasoning", reasoning)
        line("Totals", total)
        appendLine("Missing counts are unknown, not zero. HTTP status does not show charges.")
    }
}

package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentUsage
import java.io.IOException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response
import kotlin.coroutines.CoroutineContext

internal object ModelRetry : CoroutineContext.Element, CoroutineContext.Key<ModelRetry> {
    override val key: CoroutineContext.Key<ModelRetry> get() = this
}

internal data class PlanReceipt(
    val posts: Int,
    val accepted: Int,
    val rejected: Int,
    val retries: Int,
    val purpose: RequestPurpose,
    val terminal: PlanTerminal?,
    val usage: AgentUsage?,
)

// OkHttp can start more than one exchange for one Call. DNS and connection setup are not POSTs.
internal class PlanExchanges : EventListener() {
    private var posts = 0
    private var accepted = 0
    private var rejected = 0

    private var inFlight = false
    private var status: Int? = null
    private var changedRoute = false

    @Synchronized override fun callStart(call: Call) { inFlight = true }
    @Synchronized override fun callEnd(call: Call) { inFlight = false }
    @Synchronized override fun callFailed(call: Call, ioe: IOException) { inFlight = false }

    @Synchronized override fun requestHeadersStart(call: Call) {
        posts++
    }

    @Synchronized override fun responseHeadersEnd(call: Call, response: Response) {
        status = response.code
        changedRoute = changedRoute || response.request.url != call.request().url
        if (response.isSuccessful) accepted++ else rejected++
    }

    @Synchronized fun attemptReceipt(facts: AttemptFacts?, completed: Boolean): ProviderAttemptReceipt {
        // A cancelled call can still be racing requestHeadersStart. Only a settled zero is known.
        val started = if (posts == 0 && inFlight) -1 else posts
        val single = posts == 1 && accepted + rejected == 1
        val result = facts?.finish(completed && single && accepted == 1)
        return ProviderAttemptReceipt(started, status.takeIf { single }, when {
            !single || accepted != 1 -> null
            changedRoute -> CacheObservation(CacheOutcome.Unsupported)
            else -> result
        })
    }

    @Synchronized fun mayHaveRun() = posts > rejected

    @Synchronized fun receipt(stream: ResponsesAgentStream, retry: Boolean, purpose: RequestPurpose): PlanReceipt? {
        if (posts == 0) return null
        return PlanReceipt(posts, accepted, rejected, if (retry) posts else posts - 1, purpose,
            stream.terminal, stream.finalUsage)
    }
}

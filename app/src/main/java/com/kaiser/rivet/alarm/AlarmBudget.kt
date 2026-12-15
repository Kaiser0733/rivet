package com.kaiser.rivet.alarm

import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.MAX_SSE_RESPONSE_BYTES
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.RequestPurpose
import com.kaiser.rivet.provider.SingleReply
import kotlinx.coroutines.withContext

internal class AlarmBudget(
    private val downstream: ProviderClient,
    private val progress: suspend (answered: Boolean) -> Unit,
) : ProviderClient by downstream {
    private var requests = 0
    private var actions = 0

    override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                     onDelta: (String) -> Unit): AgentResponse {
        check(request.purpose == RequestPurpose.Conversation && ++requests <= MAX_WAKE_REQUESTS)
        if (requests == 1) progress(false)
        val response = withContext(SingleReply(MAX_SSE_RESPONSE_BYTES)) {
            downstream.streamAgent(request, onReasoning, onDelta)
        }
        progress(true)
        actions += response.toolCalls.size
        check(actions <= 12)
        return response
    }
}

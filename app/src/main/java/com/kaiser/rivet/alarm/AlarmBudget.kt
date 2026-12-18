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
    private var triedToRearm = false

    override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                     onDelta: (String) -> Unit): AgentResponse {
        check(request.purpose == RequestPurpose.Conversation)
        progress(false)
        val response = withContext(SingleReply(MAX_SSE_RESPONSE_BYTES)) {
            downstream.streamAgent(request, onReasoning, onDelta)
        }
        progress(true)
        val rearm = request.tools.none { it.name == AlarmTool.NAME } &&
            response.toolCalls.isNotEmpty() && response.toolCalls.all { AlarmTool.handles(it.name) }
        if (triedToRearm && rearm) throw RepeatedAlarmRequest()
        triedToRearm = rearm
        // Format characters alone pass isNotBlank but leave no visible answer. Keep usage intact.
        if (response.toolCalls.isEmpty() && response.text.all {
                it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT
            }) return response.copy(text = "")
        return response
    }
}

internal class RepeatedAlarmRequest : Exception()

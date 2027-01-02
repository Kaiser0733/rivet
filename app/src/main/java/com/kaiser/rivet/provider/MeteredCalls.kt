package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ActionAuthority
import com.kaiser.rivet.agent.ActionDispatch
import com.kaiser.rivet.agent.requireCurrentAction
import com.kaiser.rivet.agent.AgentResponse
import com.kaiser.rivet.agent.AgentUsage
import com.kaiser.rivet.agent.SpendAccounting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal fun ProviderClient.metered(record: suspend (AgentUsage, Boolean) -> Unit): ProviderClient {
    val client = this
    return object : ProviderClient by client {
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            var sawOutput = false
            fun observe(deliver: (String) -> Unit): (String) -> Unit = { delta ->
                if (delta.isNotEmpty()) sawOutput = true
                deliver(delta)
            }
            val response = try {
                client.streamAgent(request, observe(onReasoning), observe(onDelta))
            } catch (e: Exception) {
                // A rejected prompt didn't run. A broken stream may already have been billed.
                val receipt = (e as? ProviderError)?.billedUsage
                if (sawOutput || receipt != null || e is ProviderError.IncompleteGeneration || e is ProviderError.Timeout ||
                    e is CancellationException || e is ProviderError.Server || e === ProviderError.EmptyResponse ||
                    e is ProviderError.InvalidResponse || e is ProviderError.ResponseTooLarge ||
                    (e is ProviderError.Network && e.reason !in setOf("dns", "connect", "tls", "permission"))) {
                    withContext(NonCancellable) { record(receipt ?: AgentUsage(), false) }
                }
                throw e
            }
            val usage = response.usage ?: withContext(Dispatchers.Default + NonCancellable) {
                estimate(request, response)
            }
            withContext(NonCancellable) { record(usage, response.usage == null) }
            return response
        }
    }
}

private fun estimate(request: AgentRequest, response: AgentResponse): AgentUsage {
    val input = request.messages.sumOf { message ->
        message.text.length.toLong() + message.toolCalls.sumOf { it.name.length.toLong() + it.arguments.length } +
            message.toolResults.sumOf { it.content.length.toLong() }
    } + request.system.length + request.tools.sumOf {
        it.name.length.toLong() + it.description.length + it.parameters.toString().length
    }
    val output = response.text.length.toLong() + (response.reasoning?.text?.length ?: 0) +
        response.toolCalls.sumOf { it.arguments.length.toLong() }
    return SpendAccounting.estimatedUsage(input, output)
}

// Summary and archive calls use the same admitted data scope as the main request.
internal fun ProviderClient.inActionScope(authority: ActionAuthority): ProviderClient {
    val client = this
    return object : ProviderClient by client {
        override suspend fun streamAgent(request: AgentRequest, onReasoning: (String) -> Unit,
                                         onDelta: (String) -> Unit): AgentResponse {
            val dispatch = ActionDispatch { if (authority.isLive()) null else "workspace_changed" }
            return try {
                withContext(dispatch) {
                    requireCurrentAction()
                    client.streamAgent(request, onReasoning, onDelta)
                }
            } finally {
                dispatch.close()
            }
        }
    }
}

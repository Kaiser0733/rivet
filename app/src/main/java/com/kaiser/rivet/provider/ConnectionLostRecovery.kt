package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.AgentRole

/**
 * A lost connection after dispatch may still have been billed, so Rivet never blindly resends.
 * The only safe automatic recovery is a *credential-free* first request: the session has no
 * model answer yet, so retrying a single failed POST cannot duplicate a charged response or
 * tool result. Once the model has produced any assistant turn, or if the stream already
 * delivered payload bytes, the uncertain-delivery error stays and the user chooses Retry.
 */
internal fun canRecoverWithoutResend(messages: List<AgentMessage>, error: ProviderError): Boolean {
    if (error !is ProviderError.Network || error.reason != "connection_lost") return false
    return messages.none { message ->
        message.role == AgentRole.Assistant &&
            (message.text.isNotBlank() || message.toolCalls.isNotEmpty() ||
                message.reasoning != null || message.toolResults.isNotEmpty())
    }
}

internal fun ProviderError.isConnectionLost(): Boolean =
    (this is ProviderError.Network && reason != "permission" && reason != "dns" &&
        reason != "connect" && reason != "tls") || this is ProviderError.Timeout

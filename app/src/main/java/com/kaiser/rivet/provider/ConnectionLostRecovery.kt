package com.kaiser.rivet.provider

/**
 * A lost connection without a model payload can still follow a dispatched POST the provider
 * received, so Rivet never blindly resends it; only proven pre-dispatch failures (`dns`,
 * `connect`) retry automatically, and uncertain drops require an explicit user Retry.
 */
internal fun canRecoverWithoutResend(error: ProviderError): Boolean = false

internal fun ProviderError.isConnectionLost(): Boolean =
    (this is ProviderError.Network && reason != "permission" && reason != "dns" &&
        reason != "connect" && reason != "tls") || this is ProviderError.Timeout

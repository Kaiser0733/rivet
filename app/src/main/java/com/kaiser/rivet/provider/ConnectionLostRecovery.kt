package com.kaiser.rivet.provider

/**
 * A lost connection after dispatch may still have been billed, so Rivet never blindly resends.
 * [Http.kt] marks a connection loss as `connection_lost` only when that request attempt ended
 * before delivering any model payload (no response headers or zero decoded SSE data). The
 * retry then resends the same request after bounded backoff/reconnect; a progressed stream or
 * any delivered payload keeps the uncertain-delivery error and the user chooses Retry.
 */
internal fun canRecoverWithoutResend(error: ProviderError): Boolean =
    error is ProviderError.Network && error.reason == "connection_lost"

internal fun ProviderError.isConnectionLost(): Boolean =
    (this is ProviderError.Network && reason != "permission" && reason != "dns" &&
        reason != "connect" && reason != "tls") || this is ProviderError.Timeout

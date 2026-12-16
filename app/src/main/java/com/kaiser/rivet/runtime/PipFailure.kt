package com.kaiser.rivet.runtime

private val pipInstall = Regex("""^\s*(?:python(?:3(?:\.12)?)?\s+-m\s+)?pip3?\s+install(?:\s|$)""")

internal fun pipFailureHint(command: String, result: RuntimeCommandResult): String? {
    if (result.exitCode == null || result.exitCode == 0 || result.timedOut ||
        result.toolchainWarning != null || !pipInstall.containsMatchIn(command)) return null
    // pip 24 prints the reason on stdout, then "no matching distribution" on stderr.
    val message = result.stdout + "\n" + result.stderr
    return when {
        "Sandbox Python could not load" in message -> null
        "CERTIFICATE_VERIFY_FAILED" in message || "problem confirming the ssl certificate" in message ->
            "pip could not verify the server certificate. Check the index, clock and CA bundle."
        "Failed to establish a new connection" in message || "Could not fetch URL" in message ||
            "Retrying (" in message -> "pip could not reach the index reliably. Wheel availability is unknown."
        "is not a supported wheel on this platform" in message ->
            "Wheel tags do not match this Python and platform. Check the Android ABI."
        "No matching distribution found" in message ->
            "Check the package, version and index. A compatible Android wheel may not exist."
        else -> null
    }
}

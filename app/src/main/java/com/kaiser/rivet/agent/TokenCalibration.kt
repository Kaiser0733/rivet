package com.kaiser.rivet.agent

/** Coarse input classes used to calibrate Rivet's byte-based token estimate. */
enum class InputKind { Text, Code, Base64, Image }

/**
 * Per-session ratio between reported provider input tokens and Rivet's estimate.
 * It never changes model limits; it only makes the next budget check less naive.
 */
data class TokenCalibration(private val factors: Map<InputKind, Double> = emptyMap()) {
    fun factor(kind: InputKind = InputKind.Text): Double =
        factors[kind]?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    fun calibrate(estimated: Long, kind: InputKind = InputKind.Text): Long =
        (estimated * factor(kind)).toLong().coerceAtLeast(0)

    fun observe(kind: InputKind, estimated: Long, reported: Long): TokenCalibration {
        if (estimated <= 0 || reported <= 0) return this
        val ratio = (reported.toDouble() / estimated).coerceIn(0.5, 2.0)
        val previous = factors[kind] ?: 1.0
        // A quarter-step keeps one noisy turn from moving the estimate violently.
        val next = (previous * 0.75 + ratio * 0.25).coerceIn(0.5, 2.0)
        return copy(factors = factors + (kind to next))
    }
}

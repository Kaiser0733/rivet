package com.kaiser.rivet.browser

internal fun browserBitmapSize(width: Int, height: Int, maxEdge: Int?): Pair<Int, Int> {
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(1)
    val edge = maxOf(w, h)
    if (maxEdge == null || edge <= maxEdge) return w to h
    return (w.toLong() * maxEdge / edge).toInt().coerceAtLeast(1) to
        (h.toLong() * maxEdge / edge).toInt().coerceAtLeast(1)
}

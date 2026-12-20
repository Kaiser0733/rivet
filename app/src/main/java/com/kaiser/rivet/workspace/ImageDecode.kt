package com.kaiser.rivet.workspace

// BitmapFactory honours power-of-two samples only. A cap may undershoot by up to
// two; a display target must stay at or above the screen pixels shown on it.
internal fun cappedImageSampleSize(edge: Int, maxEdge: Int): Int {
    if (edge <= maxEdge) return 1
    var sample = 1
    while (edge / sample > maxEdge) sample *= 2
    return sample
}

internal fun displayImageSampleSize(edge: Int, displayEdge: Int): Int {
    if (edge <= displayEdge) return 1
    var sample = 1
    while (edge / (sample * 2) >= displayEdge) sample *= 2
    return sample
}

// A display target can sit between power-of-two steps and ask for a larger bitmap
// than the old fixed cap did; keep the heavier of the two samples so this never
// decodes more pixels than the previous cap.
internal fun inlineImageSampleSize(edge: Int, displayEdge: Int, capEdge: Int): Int =
    maxOf(cappedImageSampleSize(edge, capEdge), displayImageSampleSize(edge, displayEdge))

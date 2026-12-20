package com.kaiser.rivet.ui.chat

import kotlin.math.ceil

internal const val CHAT_CONTENT_MAX_WIDTH_DP = 748f
internal const val USER_BUBBLE_MAX_WIDTH_RATIO = 0.702f
internal const val USER_BUBBLE_MAX_PARENT_FRACTION = 0.82f
internal const val INLINE_IMAGE_MAX_WIDTH_DP = 320f
internal const val INLINE_IMAGE_MAX_HEIGHT_DP = 280f
internal const val INLINE_IMAGE_MAX_EDGE_PX = 1280

internal fun userBubbleMaxWidth(availableWidthDp: Float): Float {
    val width = availableWidthDp.coerceAtLeast(0f)
    return minOf(CHAT_CONTENT_MAX_WIDTH_DP * USER_BUBBLE_MAX_WIDTH_RATIO, width * USER_BUBBLE_MAX_PARENT_FRACTION)
}


internal fun conversationWidth(availableWidthDp: Float): Float =
    availableWidthDp.coerceIn(0f, 1_040f)

internal fun chatPaneFraction(availableWidthDp: Float, requested: Float): Float {
    val usable = (availableWidthDp - 14f).coerceAtLeast(0f)
    if (usable < 540f) return requested.coerceIn(0.42f, 0.58f)
    val minimum = 270f / usable
    return requested.coerceIn(maxOf(0.32f, minimum), minOf(0.72f, 1f - minimum))
}

internal fun inlineMessageImageSize(
    imageWidth: Float,
    imageHeight: Float,
    chatWidth: Float,
    screenHeight: Float,
): Pair<Float, Float> {
    val widthLimit = minOf(chatWidth * 0.55f, INLINE_IMAGE_MAX_WIDTH_DP)
    val heightLimit = minOf(screenHeight * 0.46f, INLINE_IMAGE_MAX_HEIGHT_DP)
    val scale = minOf(1f, widthLimit / imageWidth, heightLimit / imageHeight)
    return imageWidth * scale to imageHeight * scale
}

internal fun inlineImageDecodeEdge(density: Float): Int =
    ceil(INLINE_IMAGE_MAX_WIDTH_DP * density).toInt().coerceIn(1, INLINE_IMAGE_MAX_EDGE_PX)

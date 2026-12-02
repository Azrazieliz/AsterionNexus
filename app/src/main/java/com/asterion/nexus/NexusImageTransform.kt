package com.asterion.nexus

import kotlin.math.max

/** Image-center transform shared by pinch, panning and double tap. */
internal object NexusImageTransform {
    data class Value(val scale: Float, val x: Float, val y: Float)

    fun apply(current: Value, zoom: Float, dx: Float, dy: Float, anchorX: Float, anchorY: Float,
              viewWidth: Float, viewHeight: Float, fittedWidth: Float, fittedHeight: Float,
              maxScale: Float): Value {
        if (!listOf(current.scale, current.x, current.y, zoom, dx, dy, anchorX, anchorY,
                viewWidth, viewHeight, fittedWidth, fittedHeight, maxScale).all { it.isFinite() } ||
            current.scale <= 0f || zoom <= 0f || viewWidth <= 0f || viewHeight <= 0f ||
            fittedWidth <= 0f || fittedHeight <= 0f) return current
        val next = (current.scale * zoom).coerceIn(1f, max(1f, maxScale))
        if (next <= 1.01f) return Value(1f, 0f, 0f)
        val factor = next / current.scale
        val focalX = anchorX - viewWidth / 2f
        val focalY = anchorY - viewHeight / 2f
        val limitX = ((fittedWidth * next - viewWidth) / 2f).coerceAtLeast(0f)
        val limitY = ((fittedHeight * next - viewHeight) / 2f).coerceAtLeast(0f)
        return Value(next,
            (focalX + (current.x - focalX) * factor + dx).coerceIn(-limitX, limitX),
            (focalY + (current.y - focalY) * factor + dy).coerceIn(-limitY, limitY))
    }
}

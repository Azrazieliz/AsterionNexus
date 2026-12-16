package com.asterion.nexus

import kotlin.math.max

/** Image-center transform shared by pinch, panning and double tap. */
internal object NexusImageTransform {
    data class Value(val scale: Float, val x: Float, val y: Float)

    fun apply(current: Value, zoom: Float, dx: Float, dy: Float, anchorX: Float, anchorY: Float,
              viewWidth: Float, viewHeight: Float, fittedWidth: Float, fittedHeight: Float,
              maxScale: Float, visible:NexusImageRegion.Slice?=null): Value {
        if (!listOf(current.scale, current.x, current.y, zoom, dx, dy, anchorX, anchorY,
                viewWidth, viewHeight, fittedWidth, fittedHeight, maxScale).all { it.isFinite() } ||
            current.scale <= 0f || zoom <= 0f || viewWidth <= 0f || viewHeight <= 0f ||
            fittedWidth <= 0f || fittedHeight <= 0f) return current
        val next = (current.scale * zoom).coerceIn(1f, max(1f, maxScale))
        if (next <= 1.01f) return Value(1f, 0f, 0f)
        if(visible?.matches(viewWidth,viewHeight)==false)return current
        val factor = next / current.scale
        val focalX = anchorX - viewWidth / 2f
        val focalY = anchorY - viewHeight / 2f
        // Zoom owns the gesture, so the parent list cannot scroll hidden
        // ends into view. Constrain the transformed image to the visible
        // band, keeping gesture coordinates relative to the original item.
        val x=visible?.takeIf{it.horizontal}
        val y=visible?.takeUnless{it.horizontal}
        val centerX=x?.centerShift?:0f
        val centerY=y?.centerShift?:0f
        val limitX = ((fittedWidth * next - (x?.pixels?.toFloat()?:viewWidth)) / 2f).coerceAtLeast(0f)
        val limitY = ((fittedHeight * next - (y?.pixels?.toFloat()?:viewHeight)) / 2f).coerceAtLeast(0f)
        return Value(next,
            (focalX + (current.x - focalX) * factor + dx).coerceIn(centerX-limitX,centerX+limitX),
            (focalY + (current.y - focalY) * factor + dy).coerceIn(centerY-limitY,centerY+limitY))
    }
}

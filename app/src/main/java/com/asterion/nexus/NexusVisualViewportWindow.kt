package com.asterion.nexus

/** Exact source positions for a display viewport, not admissible lesson-grid
 * dimensions. Low memory narrows the visible area; it does not resample it. */
internal data class NexusVisualViewportWindow(val left: Int, val top: Int, val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height

    fun requireInside(originalWidth: Int, originalHeight: Int) {
        require(left >= 0 && top >= 0 && width > 0 && height > 0 &&
            left <= originalWidth.toLong() - width && top <= originalHeight.toLong() - height &&
            width <= MAX_EDGE && height <= MAX_EDGE && pixels <= MAX_PIXELS)
    }

    /** Move by source pixels, keeping the same orientation and sampling.
     * Promotion of a position at an image edge must not create blank pixels. */
    fun panBy(originalWidth: Int, originalHeight: Int, dx: Int, dy: Int): NexusVisualViewportWindow {
        requireInside(originalWidth, originalHeight)
        return copy(
            left = (left.toLong() + dx).coerceIn(0L, (originalWidth - width).toLong()).toInt(),
            top = (top.toLong() + dy).coerceIn(0L, (originalHeight - height).toLong()).toInt())
    }

    companion object {
        const val MAX_EDGE = 1_024
        const val MAX_PIXELS = 512L * 1_024L

        fun at(originalWidth: Int, originalHeight: Int, viewportWidth: Int, viewportHeight: Int,
               centerX: Int, centerY: Int, pixelBudget: Long): NexusVisualViewportWindow? {
            if (originalWidth <= 0 || originalHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0 ||
                pixelBudget <= 0) return null
            val limit = minOf(pixelBudget, MAX_PIXELS)
            var width = minOf(originalWidth, viewportWidth, MAX_EDGE)
            var height = minOf(originalHeight, viewportHeight, MAX_EDGE)
            while (width.toLong() * height > limit) {
                if (width >= height) width = (width / 2).coerceAtLeast(1)
                else height = (height / 2).coerceAtLeast(1)
            }
            val left = (centerX.toLong() - width / 2).coerceIn(0L, (originalWidth - width).toLong()).toInt()
            val top = (centerY.toLong() - height / 2).coerceIn(0L, (originalHeight - height).toLong()).toInt()
            return NexusVisualViewportWindow(left, top, width, height).also {
                it.requireInside(originalWidth, originalHeight)
            }
        }
    }
}

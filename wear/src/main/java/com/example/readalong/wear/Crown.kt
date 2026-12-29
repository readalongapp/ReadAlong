package com.example.readalong.wear

/** Wear sends a burst of scroll events for a single turn on some crowns. */
internal class Crown {
    private var lastStep = Long.MIN_VALUE
    private var lastDirection = 0

    fun step(axis: Float, timeMs: Long): Int {
        if (!axis.isFinite() || axis == 0f) return 0
        // AXIS_SCROLL uses the opposite sign to Compose verticalScrollPixels.
        val direction = if (axis < 0) 1 else -1
        if (direction == lastDirection && timeMs - lastStep < 100L) return 0
        lastDirection = direction
        lastStep = timeMs
        return direction
    }
}

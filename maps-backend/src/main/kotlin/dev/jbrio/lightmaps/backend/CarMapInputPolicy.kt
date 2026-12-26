package dev.jbrio.lightmaps.backend

import kotlin.math.abs

/** Sanitizes untrusted gesture and viewport values arriving from the car protocol. */
internal object CarMapInputPolicy {
    const val MAX_SCROLL_FRACTION = 2f
    const val MAX_SCALE_FACTOR = 4f

    data class Scroll(val dx: Double, val dy: Double)

    data class Scale(val factor: Float, val focusX: Float, val focusY: Float)

    data class Viewport(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun scroll(dx: Float, dy: Float): Scroll? {
        if (!dx.isFinite() || !dy.isFinite()) return null
        if (abs(dx) > MAX_SCROLL_FRACTION || abs(dy) > MAX_SCROLL_FRACTION) return null
        return Scroll(dx.toDouble(), dy.toDouble())
    }

    fun scale(factor: Float, focusX: Float, focusY: Float): Scale? {
        if (!factor.isFinite() || !focusX.isFinite() || !focusY.isFinite()) return null
        if (factor <= 0f || factor > MAX_SCALE_FACTOR) return null
        return Scale(factor, focusX.coerceIn(0f, 1f), focusY.coerceIn(0f, 1f))
    }

    fun viewport(left: Float, top: Float, right: Float, bottom: Float): Viewport? {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
        if (left < 0f || top < 0f || right > 1.001f || bottom > 1.001f) return null
        if (right - left < 0.05f || bottom - top < 0.05f) return null
        return Viewport(left, top, right, bottom)
    }
}

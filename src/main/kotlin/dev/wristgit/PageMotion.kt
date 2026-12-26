package dev.wristgit

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

internal fun tabPosition(from: Int, to: Int, offset: Float, width: Int): Float {
    val fraction = (abs(offset) / width.coerceAtLeast(1)).coerceAtMost(1f)
    return from + (to - from) * fraction
}

/** Match release velocity where possible, then smoothly decelerate to a stop. */
internal class PageMotion(distance: Float, width: Int, velocity: Float, scale: Float) {
    private val travel = abs(distance)
    private val speed = if (distance * velocity > 0) abs(velocity) else 0f
    private val normal = 115f + 205f * sqrt((travel / width.coerceAtLeast(1)).coerceAtMost(1f))
    private val millis = if (speed > 0f) minOf(normal, 2400f * travel / speed) else normal
    val duration = if (travel < 1f) 0L else (millis.coerceAtLeast(85f) * scale).roundToLong()
    private val slope = (speed * duration / (1000f * travel.coerceAtLeast(1f))).coerceIn(0f, 3f)

    // Cubic Hermite curve, with zero terminal velocity and no overshoot.
    fun progress(t: Float): Float = t * t * (3 - 2 * t) + slope * t * (1 - t) * (1 - t)
}

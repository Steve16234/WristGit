package dev.wristgit

import android.view.animation.Interpolator
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Evaluate a cubic-bezier easing curve (x1, y1, x2, y2) at input x. Pure JVM math. */
internal fun md3Bezier(input: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val t = input.coerceIn(0f, 1f)
    if (t == 0f || t == 1f) return t
    fun sample(u: Float, a: Float, b: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * a + 3f * inv * u * u * b + u * u * u
    }
    fun slope(u: Float, a: Float, b: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * a + 6f * inv * u * (b - a) + 3f * u * u * (1f - b)
    }
    var lo = 0f
    var hi = 1f
    var u = t
    repeat(10) {
        val x = sample(u, x1, x2)
        if (abs(x - t) < 1e-5f) return sample(u, y1, y2)
        if (x < t) lo = u else hi = u
        val dx = slope(u, x1, x2)
        val next = if (dx > 1e-4f) u - (x - t) / dx else (lo + hi) / 2f
        u = if (next in lo..hi) next else (lo + hi) / 2f
    }
    return sample((lo + hi) / 2f, y1, y2)
}

internal fun md3Bezier(input: Float, curve: FloatArray): Float =
    md3Bezier(input, curve[0], curve[1], curve[2], curve[3])

/** Material Design 3 motion tokens: durations, easing curves and state layer opacity. */
internal object Md3Motion {
    const val SHORT2 = 150L
    const val SHORT4 = 250L
    const val MEDIUM1 = 300L

    /** Standard MD3 emphasized curves as (x1, y1, x2, y2). */
    val EMPHASIZED = floatArrayOf(0.2f, 0f, 0f, 1f)
    val EMPHASIZED_DECELERATE = floatArrayOf(0.05f, 0.7f, 0.1f, 1f)
    val EMPHASIZED_ACCELERATE = floatArrayOf(0.3f, 0f, 0.8f, 0.15f)

    val enter = Easing(EMPHASIZED_DECELERATE)
    val exit = Easing(EMPHASIZED_ACCELERATE)
    val standard = Easing(EMPHASIZED)

    fun duration(base: Long, scale: Float): Long =
        if (scale <= 0f) 0L else (base * scale).roundToLong().coerceAtLeast(1L)

    /** MD3 state layer: translucent ink over a component on pressed/hover/focus. */
    fun stateLayer(ink: Int, opacity: Float = 0.12f): Int =
        (ink and 0xffffff) or ((opacity * 255f).roundToInt().coerceIn(0, 255) shl 24)

    class Easing(private val curve: FloatArray) : Interpolator {
        override fun getInterpolation(input: Float): Float =
            md3Bezier(input, curve[0], curve[1], curve[2], curve[3])
    }
}

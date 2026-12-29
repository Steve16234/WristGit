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
    const val SHORT3 = 200L
    const val SHORT4 = 250L
    const val MEDIUM1 = 300L

    /** Standard MD3 emphasized curves as (x1, y1, x2, y2). */
    val EMPHASIZED = floatArrayOf(0.2f, 0f, 0f, 1f)
    val EMPHASIZED_DECELERATE = floatArrayOf(0.05f, 0.7f, 0.1f, 1f)
    val EMPHASIZED_ACCELERATE = floatArrayOf(0.3f, 0f, 0.8f, 0.15f)

    val enter = Easing(EMPHASIZED_DECELERATE)
    val exit = Easing(EMPHASIZED_ACCELERATE)
    val standard = Easing(EMPHASIZED)
    val spring = Md3Spring.EXPRESSIVE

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

/**
 * Damped harmonic spring behind Material 3 Expressive spatial motion.
 * Pre-samples the physical solution once so it can be used as an Interpolator.
 */
internal class Md3Spring(
    stiffness: Float = 300f,
    damping: Float = 26f,
    mass: Float = 1f,
    settleMs: Long = 450L
) : Interpolator {
    private val samples = FloatArray(STEPS + 1)

    init {
        var x = 0f
        var v = 0f
        val dt = settleMs / 1000f / STEPS
        for (i in 0..STEPS) {
            samples[i] = x
            val accel = (-stiffness * (x - 1f) - damping * v) / mass
            v += accel * dt
            x += v * dt
        }
        // Align the tail to 1 without flattening the physical overshoot.
        val residual = 1f - samples[STEPS]
        for (i in 0..STEPS) samples[i] += residual * (i.toFloat() / STEPS)
        samples[STEPS] = 1f
    }

    override fun getInterpolation(input: Float): Float {
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        val pos = input * STEPS
        val i = pos.toInt().coerceIn(0, STEPS - 1)
        val f = pos - i
        return samples[i] + (samples[i + 1] - samples[i]) * f
    }

    companion object {
        private const val STEPS = 120

        /** Light overshoot (~3%) for expressive spatial transitions. */
        val EXPRESSIVE = Md3Spring(300f, 26f, 1f, 450L)

        /** Critically damped, no overshoot, for functional transitions. */
        val STANDARD = Md3Spring(380f, 40f, 1f, 400L)
    }
}

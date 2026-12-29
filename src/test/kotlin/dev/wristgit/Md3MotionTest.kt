package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.roundToInt

class Md3MotionTest {
    @Test fun emphasizedEasingIsMonotoneAndBounded() {
        for (curve in listOf(Md3Motion.EMPHASIZED, Md3Motion.EMPHASIZED_DECELERATE,
            Md3Motion.EMPHASIZED_ACCELERATE)) {
            assertEquals(0f, md3Bezier(0f, curve), .0001f)
            assertEquals(1f, md3Bezier(1f, curve), .0001f)
            for (step in 1..100) {
                val now = md3Bezier(step / 100f, curve)
                val before = md3Bezier((step - 1) / 100f, curve)
                assertTrue("curve $curve at $step", now >= before - .0001f)
                assertTrue("curve $curve bounded at $step", now in 0f..1.0001f)
            }
        }
    }

    @Test fun decelerateLeadsAndAccelerateLags() {
        val mid = .25f
        assertTrue(md3Bezier(mid, Md3Motion.EMPHASIZED_DECELERATE) > mid)
        assertTrue(md3Bezier(mid, Md3Motion.EMPHASIZED_ACCELERATE) < mid)
        assertTrue(md3Bezier(.5f, Md3Motion.EMPHASIZED) > .5f)
    }

    @Test fun expressiveSpringOvershootsSlightlyWhileStandardIsMonotone() {
        val expressive = Md3Spring.EXPRESSIVE
        assertEquals(0f, expressive.getInterpolation(0f), .0001f)
        assertEquals(1f, expressive.getInterpolation(1f), .0001f)
        var peak = 0f
        for (step in 1..100) peak = max(peak, expressive.getInterpolation(step / 100f))
        assertTrue("expressive overshoot $peak", peak in 1.01f..1.06f)
        assertTrue(expressive.getInterpolation(.2f) > .2f)

        val standard = Md3Spring.STANDARD
        assertEquals(0f, standard.getInterpolation(0f), .0001f)
        assertEquals(1f, standard.getInterpolation(1f), .0001f)
        for (step in 1..100) {
            assertTrue("standard step $step",
                standard.getInterpolation(step / 100f) >= standard.getInterpolation((step - 1) / 100f) - .0001f)
        }
    }

    @Test fun durationRespectsSettingAndStateLayerKeepsInk() {
        assertEquals(0L, Md3Motion.duration(Md3Motion.MEDIUM1, 0f))
        assertEquals(300L, Md3Motion.duration(Md3Motion.MEDIUM1, 1f))
        assertEquals(180L, Md3Motion.duration(Md3Motion.MEDIUM1, .6f))
        assertEquals(450L, Md3Motion.duration(Md3Motion.MEDIUM1, 1.5f))
        val layer = Md3Motion.stateLayer(0xff3fb950.toInt(), .12f)
        assertEquals(0x3fb950, layer and 0xffffff)
        assertEquals((0.12f * 255f).roundToInt(), (layer ushr 24) and 0xff)
    }
}

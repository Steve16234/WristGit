package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageMotionTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun indicatorTracksBothDirectionsAndLongJumps() {
        assertEquals(.5f, tabPosition(0, 1, -96f, 192), .001f)
        assertEquals(1.25f, tabPosition(2, 1, 150f, 200), .001f)
        assertEquals(1f, tabPosition(0, 2, -100f, 200), .001f)
        assertEquals(0f, tabPosition(0, 1, 0f, 200), .001f)
        assertEquals(1f, tabPosition(0, 1, -220f, 200), .001f)
    }

    @Test fun settleIsMonotoneAndStopsAtTarget() {
        for (velocity in listOf(-3600f, -100f, 0f, 350f, 5000f)) {
            val motion = PageMotion(140f, 240, velocity, 1f)
            assertEquals(0f, motion.progress(0f), .0001f)
            assertEquals(1f, motion.progress(1f), .0001f)
            for (step in 1..100) {
                assertTrue(motion.progress(step / 100f) >= motion.progress((step - 1) / 100f))
            }
            assertTrue(motion.progress(.99f) > .999f)
        }
    }

    @Test fun releaseSpeedAndSettingsAffectDuration() {
        val standard = PageMotion(-200f, 240, 0f, 1f)
        val flick = PageMotion(-200f, 240, -2400f, 1f)
        assertTrue(flick.duration < standard.duration)
        assertTrue(flick.progress(.1f) > standard.progress(.1f))
        assertTrue(PageMotion(200f, 240, 0f, 1.5f).duration > standard.duration)
        assertEquals(0L, PageMotion(200f, 240, 0f, 0f).duration)
    }
}

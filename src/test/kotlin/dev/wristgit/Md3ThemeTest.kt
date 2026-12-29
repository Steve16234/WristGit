package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Md3ThemeTest {
    @Test fun allPalettesMeetTextContrastInBothModes() {
        for (palette in Palette.entries) {
            for (day in listOf(true, false)) {
                val c = md3Colors(palette, day)
                assertTrue("$palette day=$day primary/onPrimary", contrastRatio(c.primary, c.onPrimary) >= 4.5f)
                assertTrue("$palette day=$day primaryContainer/onPrimaryContainer",
                    contrastRatio(c.primaryContainer, c.onPrimaryContainer) >= 4.5f)
                assertTrue("$palette day=$day surface/onSurface", contrastRatio(c.surface, c.onSurface) >= 4.5f)
                assertTrue("$palette day=$day secondaryContainer/onSecondaryContainer",
                    contrastRatio(c.secondaryContainer, c.onSecondaryContainer) >= 4.5f)
                assertTrue("$palette day=$day error/onError", contrastRatio(c.error, c.onError) >= 4.5f)
            }
        }
    }

    @Test fun surfaceTonalStepsAreMonotonic() {
        for (palette in Palette.entries) {
            val light = md3Colors(palette, true)
            val dark = md3Colors(palette, false)
            val lightSteps = listOf(light.surfaceContainerLowest, light.surfaceContainerLow,
                light.surfaceContainer, light.surfaceContainerHigh, light.surfaceContainerHighest)
            val darkSteps = listOf(dark.surfaceContainerLowest, dark.surfaceContainerLow,
                dark.surfaceContainer, dark.surfaceContainerHigh, dark.surfaceContainerHighest)
            for (i in 1 until lightSteps.size) {
                assertTrue("$palette light step $i", relativeLuminance(lightSteps[i]) < relativeLuminance(lightSteps[i - 1]))
                assertTrue("$palette dark step $i", relativeLuminance(darkSteps[i]) > relativeLuminance(darkSteps[i - 1]))
            }
        }
    }

    @Test fun colorHelpersKeepChannelsAndHueRotationBounded() {
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        assertEquals(black, mixColor(black, white, 0f))
        assertEquals(white, mixColor(black, white, 1f))
        assertEquals(0xff808080.toInt(), mixColor(black, white, 0.5f))
        val seed = 0xff3fb950.toInt()
        assertEquals(seed, rotateHue(seed, 0f))
        assertEquals(seed, rotateHue(seed, 360f))
        assertTrue(relativeLuminance(tonal(seed, 0.62f)) in 0.58f..0.66f)
    }
}

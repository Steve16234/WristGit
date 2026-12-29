package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Md3ThemeTest {
    @Test fun allPalettesMeetTextContrast() {
        for (palette in Palette.entries) {
            val c = md3Colors(palette, palette == Palette.GITHUB_LIGHT)
            assertTrue("$palette primary/onPrimary", contrastRatio(c.primary, c.onPrimary) >= 4.5f)
            assertTrue("$palette primaryContainer/onPrimaryContainer",
                contrastRatio(c.primaryContainer, c.onPrimaryContainer) >= 4.5f)
            assertTrue("$palette surface/onSurface", contrastRatio(c.surface, c.onSurface) >= 4.5f)
            assertTrue("$palette secondaryContainer/onSecondaryContainer",
                contrastRatio(c.secondaryContainer, c.onSecondaryContainer) >= 4.5f)
            assertTrue("$palette error/onError", contrastRatio(c.error, c.onError) >= 4.5f)
        }
    }

    @Test fun keepsOriginalGithubPalette() {
        for (palette in Palette.entries) {
            val light = md3Colors(palette, true)
            val dark = md3Colors(palette, false)
            assertEquals(palette.accent, light.primary)
            assertEquals(palette.accent, dark.primary)
            assertEquals(palette.light, light.tertiary)
            assertEquals(palette.light, dark.tertiary)
            assertEquals(0xffffffff.toInt(), light.surface)
            assertEquals(0xff000000.toInt(), dark.surface)
            assertEquals(0xff0d1117.toInt(), dark.surfaceContainerLowest)
            assertEquals(0xff161b22.toInt(), dark.surfaceContainerHigh)
            assertEquals(0xff1f2328.toInt(), light.onSurface)
            assertEquals(0xffe6edf3.toInt(), dark.onSurface)
            assertEquals(0xffd1d9e0.toInt(), light.outline)
            assertEquals(0xff30363d.toInt(), dark.outline)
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

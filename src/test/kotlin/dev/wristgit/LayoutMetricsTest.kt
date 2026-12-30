package dev.wristgit

import org.junit.Assert.assertTrue
import org.junit.Test

/** 钉住手表端「人人可用」的字号、点击热区与边缘可读性下限。 */
class LayoutMetricsTest {
    @Test fun readableTextFloor() {
        assertTrue(LayoutMetrics.minText >= 12)
        assertTrue(LayoutMetrics.bodyText >= LayoutMetrics.minText)
        assertTrue(LayoutMetrics.titleText > LayoutMetrics.bodyText)
    }

    @Test fun tapTargetsAreThumbFriendly() {
        assertTrue(LayoutMetrics.minTap >= 48)
        assertTrue(LayoutMetrics.chipTap >= 44)
        assertTrue(LayoutMetrics.headerBackTap >= 44)
        assertTrue(LayoutMetrics.tabHeight >= 40)
        assertTrue(LayoutMetrics.tabHeightRound >= 36)
        assertTrue(LayoutMetrics.tileHeightCompact >= 54)
        assertTrue(LayoutMetrics.tileHeight >= LayoutMetrics.tileHeightCompact)
    }

    @Test fun curvedEdgesStayReadable() {
        assertTrue(LayoutMetrics.curveAlphaFloor >= 0.75f)
        assertTrue(LayoutMetrics.curveScaleFloor >= 0.85f)
        for (top in 0..180 step 10) {
            assertTrue(rowScale(top, top + 30, 100f, 200) >= LayoutMetrics.curveScaleFloor)
        }
    }
}

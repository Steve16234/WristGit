package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RowScaleTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun longTextAndCenteredRowsKeepTheirSize() {
        assertEquals(1f, rowScale(10, 110, 100f, 200))
        assertEquals(1f, rowScale(190, 420, 100f, 200))
        assertEquals(1f, rowScale(60, 100, 0f, 0))
    }

    @Test fun topAndBottomScaleEquallyWhileScrolling() {
        val top = rowScale(0, 30, 100f, 200)
        assertEquals(top, rowScale(170, 200, 100f, 200))
        assertEquals(top, rowScale(80, 110, 180f, 200))
        assertTrue(top >= LayoutMetrics.curveScaleFloor && top < 1f)
        assertTrue(rowScale(20, 50, 100f, 200) > top)
    }
}

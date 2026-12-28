package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BeijingTimeTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun convertsUtcTimestampsToBeijingTime() {
        assertEquals("2026-12-28 00:05", beijingStamp("2026-12-27T16:05:04Z"))
        assertEquals("2026-12-28", beijingDate("2026-12-27T16:05:04Z"))
        assertEquals("2026-12-27", beijingDate("2026-12-27T15:59:59Z"))
        assertEquals("2026-12-28", beijingDate("2026-12-27T16:00:00Z"))
        assertEquals("2026-12-28 00:05", beijingStamp("2026-12-27T16:05:04.123Z"))
    }

    @Test fun respectsExplicitOffsetsAndPlainDates() {
        assertEquals("2026-12-27 16:05", beijingStamp("2026-12-27T16:05:04+08:00"))
        assertEquals("2026-12-28 05:05", beijingStamp("2026-12-27T16:05:04-05:00"))
        assertEquals("2026-12-27 08:00", beijingStamp("2026-12-27"))
        assertEquals("2026-12-27", beijingDate("2026-12-27"))
    }

    @Test fun fallsBackForUnparseableValues() {
        assertEquals("", beijingDate(""))
        assertEquals("", beijingStamp(""))
        assertEquals("not-a-time", beijingDate("not-a-time"))
        assertEquals("bad timestamp", beijingStamp("bad timestamp"))
        assertNull(parseInstantMillis("not-a-time"))
    }
}

package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class ShortcutsTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun pinsMoveToFrontWithoutLosingEntries() {
        val ids = listOf("code", "readme", "actions", "activity")
        assertEquals(listOf("actions", "code", "readme", "activity"),
            shortcutOrder(ids, listOf("missing", "actions", "actions", "code")))
        assertEquals(ids, shortcutOrder(ids, emptyList()))
    }

    @Test fun newestTwoPinsAndUnpin() {
        val pins = togglePin(listOf("code", "readme"), "actions")
        assertEquals(listOf("actions", "code"), pins)
        assertEquals(listOf("code"), togglePin(pins, "actions"))
    }

    @Test fun narrowOrLargeTextUsesOneColumn() {
        assertTrue(fitsPair(146, 6, 70))
        assertFalse(fitsPair(145, 6, 70))
        assertFalse(fitsPair(146, 6, 88))
        assertTrue(fitsPair(184, 6, 88))
    }
}

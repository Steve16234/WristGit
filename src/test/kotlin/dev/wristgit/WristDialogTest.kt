package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Test

class WristDialogTest {
    @Test fun buttonRowsUseSideBySidePairOnly() {
        assertEquals(0, WristDialog.dialogButtonRows(0))
        assertEquals(1, WristDialog.dialogButtonRows(1))
        assertEquals(1, WristDialog.dialogButtonRows(2))
        assertEquals(3, WristDialog.dialogButtonRows(3))
        assertEquals(4, WristDialog.dialogButtonRows(4))
    }
}

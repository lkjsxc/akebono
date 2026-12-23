package com.lkjsxc.akebono

import org.junit.Assert.assertEquals
import org.junit.Test

class StrokesTest {
    // 0 down, 1 up; 21 is the left arrow, 59 the left Shift.
    @Test fun shiftIsHeldAroundTheKeyItModifies() = assertEquals(
        listOf(Triple(0, 59, 0x41), Triple(0, 21, 0x41), Triple(1, 21, 0x41), Triple(1, 59, 0)),
        strokes(21, 0x41),
    )

    @Test fun controlStaysOnWhenShiftLifts() = assertEquals(Triple(1, 59, 0x3000), strokes(21, 0x3041).last())

    @Test fun aKeyWithoutShiftIsAlone() = assertEquals(listOf(Triple(0, 21, 0), Triple(1, 21, 0)), strokes(21, 0))
}

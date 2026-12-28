package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Pace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaceTest {
    private val ms = 1_000_000L

    @Test fun aForcedFrameBeforeTheFirstUpdateDoesNotCountUptimeAsAGap() {
        val pace = Pace()
        pace.begin(Any(), 0, 1_105_786 * ms)
        pace.begin(Any(), 1_105_910 * ms, 1_105_910 * ms)
        pace.begin(Any(), 1_105_918 * ms, 1_105_918 * ms)
        val sample = pace.take(1_105_920 * ms)
        assertEquals(124L, sample.gapMs)
        assertEquals(8L, sample.sourceGapMs)
    }

    @Test fun noNewPictureAndAReaderHoldingTheTextureLookDifferentBeforeTheNextUpdate() {
        val pace = Pace()
        val texture = Any()
        assertTrue(pace.begin(texture, ms, 100 * ms))
        pace.selected(3 * ms)
        assertEquals(Pace.Sample(1, 0, 0, 0, 1, 900, 900, 3), pace.take(1000 * ms))
        pace.released(texture, 1200 * ms)
        assertEquals(1100L, pace.take(2000 * ms).heldMs)
        assertEquals(Pace.Sample(0, 0, 0, 0, 0, 2900, 0, 0), pace.take(3000 * ms))
        assertTrue(pace.begin(texture, 4900 * ms, 4966 * ms))
        pace.released(texture, 4968 * ms)
        assertEquals(Pace.Sample(1, 4866, 4899, 0, 0, 34, 2, 0), pace.take(5000 * ms))
    }

    @Test fun repeatsDoNotCountAsNewUpdatesAndAnOldReleaseCannotClearTheNextHold() {
        val pace = Pace()
        val old = Any()
        assertTrue(pace.begin(old, ms, ms))
        assertFalse(pace.begin(Any(), ms, 18 * ms))
        pace.released(old, 19 * ms)
        pace.selected(2 * ms)
        assertEquals(Pace.Sample(2, 17, 0, 1, 1, 50, 50, 2), pace.take(68 * ms))
        pace.reset()
        assertTrue(pace.begin(Any(), ms, 5000 * ms))
        assertEquals(Pace.Sample(1, 0, 0, 0, 0, 0, 0, 0), pace.take(5000 * ms))
    }
}

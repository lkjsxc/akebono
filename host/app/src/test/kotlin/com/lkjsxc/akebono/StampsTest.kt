package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Stamps
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class StampsTest {
    private val ms = 1_000_000L

    /** Each picture arrives 20 ms after its own time, as when some wait before it, and the way takes a little longer or shorter each time. */
    @Test fun picturesKeepTheirBeatAfterARepeatedOne() {
        val stamps = Stamps()
        val beat = 8 * ms
        val sent = (0L until 200L).map { n ->
            val own = 1000 * ms + n * beat
            val arrives = own + 20 * ms + n * 7 % 5 * ms
            val time = stamps.next(own, arrives)
            if (n == 50L) stamps.next(own, arrives + 3 * ms)
            time
        }
        assertEquals(setOf(beat), sent.drop(53).zipWithNext { a, b -> b - a }.toSet())
    }

    @Test fun everyPictureIsLaterThanTheOneBefore() {
        val stamps = Stamps()
        var before = stamps.next(100 * ms, 130 * ms)
        for ((own, now) in listOf(100L to 131L, 100L to 400L, 101L to 401L, 90L to 402L, 500L to 501L)) {
            val time = stamps.next(own * ms, now * ms)
            assertTrue(time >= before + ms)
            before = time
        }
        assertEquals(500 * ms, before)
    }
}

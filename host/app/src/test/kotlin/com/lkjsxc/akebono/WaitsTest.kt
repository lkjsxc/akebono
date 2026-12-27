package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Waits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class WaitsTest {
    @After fun reset() = Waits.clear()

    @Test fun eachWaitKeepsItsOwnLast3600Samples() {
        val painted = ArrayDeque<Double>()
        val read = ArrayDeque<Double>()

        fun add(waits: Waits, samples: ArrayDeque<Double>, value: Double) {
            waits.add(value)
            samples.addLast(value)
            if (samples.size > 3600) samples.removeFirst()
        }

        fun check(waits: Waits, samples: ArrayDeque<Double>) {
            val sorted = samples.sorted()
            val expected = if (sorted.isEmpty()) null else sorted[sorted.size / 2] to sorted.last()
            assertEquals(expected, waits.summary())
        }

        for (count in listOf(36007, 3601, 10)) {
            Waits.clear()
            painted.clear()
            read.clear()
            check(Waits.painted, painted)
            check(Waits.read, read)
            for (i in 1..count) {
                add(Waits.painted, painted, if (i == 1) Double.MAX_VALUE else (i * 37 % 997).toDouble())
                if (i % 2 == 0) add(Waits.read, read, if (i % 6 == 0) Double.MIN_VALUE else 0.0)
                if (i <= 2 || i in 3599..3601 || i % 701 == 0 || i == count) {
                    check(Waits.painted, painted)
                    check(Waits.read, read)
                }
            }
        }
    }
}

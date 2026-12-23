package com.lkjsxc.akebono

import com.lkjsxc.akebono.stream.Waiting
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitingTest {
    @Test fun holdsBackAndAsksForTheLastFrame() {
        val waiting = Waiting(2)
        assertTrue(waiting.enter(10, 0))
        assertTrue(waiting.enter(20, 1))
        assertFalse(waiting.enter(30, 2))
        assertTrue(waiting.leave(10)) // 30 was turned away
        assertTrue(waiting.enter(31, 3))
        assertFalse(waiting.leave(20))
    }

    @Test fun framesTheEncoderSwallowsDoNotBlockForever() {
        val waiting = Waiting(1)
        assertTrue(waiting.enter(10, 0))
        assertFalse(waiting.enter(20, 400))
        assertTrue(waiting.enter(30, 501))
    }
}

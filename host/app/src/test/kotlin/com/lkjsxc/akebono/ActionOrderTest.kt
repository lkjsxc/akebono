package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.ActionOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionOrderTest {
    @Test fun lossAndReorderingCannotDoubleTapOrLiftBeforeDown() {
        val order = ActionOrder()
        assertFalse(order.accept(2, true))
        assertTrue(order.accept(1, true))
        assertFalse(order.accept(1, false))
        assertTrue(order.accept(2, false))
        assertFalse(order.accept(2, true))
        assertFalse(order.accept(0, true))
        assertTrue(order.accept(0, false)) // Movement is unnumbered.
        assertTrue(order.accept(3, false))
    }

    @Test fun copiesCanBridgeAStalledOrderedStreamWithoutReplayingIt() {
        val order = ActionOrder()
        assertTrue(order.accept(1, true))
        assertTrue(order.accept(2, true))
        assertFalse(order.accept(1, false))
        assertFalse(order.accept(2, false))
        assertTrue(order.accept(3, false))
    }
}

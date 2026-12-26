package com.lkjsxc.akebono

import org.junit.Assert.assertEquals
import org.junit.Test

class FingersTest {
    private val a = Any()
    private val b = Any()
    private val fingers = Fingers<String>()
    private fun down(from: Any, id: Int) { fingers.add(from, "d", id, 1f, 1f, 10); fingers.all[from to id]!!.stroke = "pressed" }
    private fun held() = fingers.all.filterValues { !it.lifting }.keys

    @Test fun whoLeavesLiftsOnlyTheirOwnWhoeverTouchedLast() {
        down(a, 0); down(b, 5)
        fingers.drop(a)
        assertEquals(setOf(b to 5), held())
        assertEquals(setOf(a to 0, b to 5), fingers.all.keys) // Still there, to be lifted on the screen.
    }

    @Test fun twoViewersMayUseTheSameNumber() {
        down(a, 0); down(b, 0)
        fingers.add(b, "u", 0, 1f, 1f, 10)
        assertEquals(setOf(a to 0), held())
    }
}

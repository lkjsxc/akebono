package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Order
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderTest {
    private fun broken(vararg times: Long) = Order().let { order -> times.map(order::breaks).count { it } }

    @Test fun picturesInOrderAreFine() = assertEquals(0, broken(0, 16, 33, 50))
    @Test fun aSkippedOrRepeatedTimeIsFine() = assertEquals(0, broken(0, 16, 16, 66, 83))
    @Test fun aPictureThatRefersToALaterOneIsToldOnce() = assertEquals(1, broken(0, 50, 16, 33, 100, 66, 83))
}

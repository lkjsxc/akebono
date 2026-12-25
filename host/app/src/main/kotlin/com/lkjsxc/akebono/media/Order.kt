package com.lkjsxc.akebono.media

/** Whether an encoder gives its pictures back in the order in which they went in. */
class Order {
    private var last = Long.MIN_VALUE

    /** True once: for the first picture that is older than one before it. */
    fun breaks(time: Long): Boolean {
        if (last == Long.MAX_VALUE) return false
        val older = time < last
        last = if (older) Long.MAX_VALUE else time
        return older
    }
}

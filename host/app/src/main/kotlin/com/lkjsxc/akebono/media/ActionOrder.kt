package com.lkjsxc.akebono.media

/**
 * The ordered channel always carries every action. A second datagram can
 * cover a lost press/release before SCTP retransmits it, but never jump a gap.
 * Runs on the session handler, so no queue, extra waits or locks are needed.
 */
internal class ActionOrder {
    private var delivered = 0L

    fun accept(number: Long, copy: Boolean): Boolean {
        if (number <= 0) return !copy
        if (number <= delivered || (copy && number != delivered + 1)) return false
        delivered = number
        return true
    }
}

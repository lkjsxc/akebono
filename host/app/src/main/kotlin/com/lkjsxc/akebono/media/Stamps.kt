package com.lkjsxc.akebono.media

/**
 * The time each picture of the screen is sent with. WebRTC ignores a picture that is not later than the one before, which a repeated one never is, so
 * that one gets a later time. It stays on the screen's own clock, which runs behind this moment by as long as a picture takes to get here: the time of
 * this moment would be later than the next pictures' own, and they would lose their even beat one after the other.
 */
class Stamps {
    private var seen = Long.MIN_VALUE
    private var arrived = 0L
    private var last = Long.MIN_VALUE

    /** [own] is the picture's own time and [now] this moment, both in nanoseconds. */
    fun next(own: Long, now: Long): Long {
        val again = own == seen
        if (!again) { seen = own; arrived = now }
        val time = if (again) own + (now - arrived) else own
        last = if (last == Long.MIN_VALUE) time else maxOf(time, last + 1_000_000)
        return last
    }
}

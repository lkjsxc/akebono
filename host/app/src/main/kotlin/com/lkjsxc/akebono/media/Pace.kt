package com.lkjsxc.akebono.media

/** How evenly pictures follow each other: how many came, and the longest time between two, since it was last asked. */
class Pace {
    private var count = 0
    private var longest = 0L
    private var last = 0L

    @Synchronized fun add(now: Long) {
        if (last != 0L) longest = maxOf(longest, now - last)
        last = now
        count++
    }

    /** As "60/18": 60 pictures, at most 18 ms apart. */
    @Synchronized fun take(): String = "$count/${Math.round(longest / 1e6)}".also { count = 0; longest = 0 }
}

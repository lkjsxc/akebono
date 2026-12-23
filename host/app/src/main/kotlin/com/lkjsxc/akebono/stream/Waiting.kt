package com.lkjsxc.akebono.stream

/**
 * The frames an encoder has been given and not yet returned. An encoder's input queue is deep: without a limit, one that is
 * slower than the screen would fill it, and everything would be seen that much later. Times are the frames' own, in microseconds.
 */
class Waiting(private val most: Int) {
    private class Frame(val time: Long, val given: Long)
    private val frames = ArrayDeque<Frame>()
    private var skipped = false

    /** Whether the frame may go in; [now] is in milliseconds. */
    @Synchronized fun enter(time: Long, now: Long): Boolean {
        // An encoder may drop a frame without a word. That must not stop the picture.
        while (frames.isNotEmpty() && now - frames.first().given > 500) frames.removeFirst()
        if (frames.size >= most) { skipped = true; return false }
        frames += Frame(time, now)
        skipped = false
        return true
    }

    /** The encoder returned the frame of this [time]. True when a newer one was turned away and should be offered again. */
    @Synchronized fun leave(time: Long): Boolean {
        while (frames.isNotEmpty() && frames.first().time <= time) frames.removeFirst()
        return skipped.also { skipped = false }
    }
}

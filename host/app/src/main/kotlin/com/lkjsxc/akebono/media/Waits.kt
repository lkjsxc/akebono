package com.lkjsxc.akebono.media

/** How long we waited for the graphics chip with each picture of the screen, in ms. */
class Waits private constructor() {
    private val times = DoubleArray(3600)
    private var next = 0
    private var size = 0

    @Synchronized fun add(ms: Double) {
        times[next] = ms
        if (++next == times.size) next = 0
        if (size < times.size) size++
    }

    /** The median and the worst of the last minute or so, or null before the first. */
    @Synchronized fun summary(): Pair<Double, Double>? {
        if (size == 0) return null
        val sorted = times.copyOf(size)
        sorted.sort()
        return sorted[size / 2] to sorted.last()
    }

    @Synchronized private fun clear() {
        next = 0
        size = 0
    }

    companion object {
        /** Until Android had painted it: before that, its memory still shows an older one. */
        val painted = Waits()
        /** Until it was read for the encoder: before that, Android must not paint over it. */
        val read = Waits()
        fun clear() { painted.clear(); read.clear() }
    }
}

package com.lkjsxc.akebono.media

/** How long we waited for the graphics chip with each picture of the screen, in ms. */
class Waits private constructor() {
    private val times = ArrayDeque<Double>()

    @Synchronized fun add(ms: Double) { times.addLast(ms); if (times.size > 3600) times.removeFirst() }

    /** The median and the worst of the last minute or so, or null before the first. */
    @Synchronized fun summary(): Pair<Double, Double>? = if (times.isEmpty()) null else times.sorted().let { it[it.size / 2] to it.last() }

    @Synchronized private fun clear() = times.clear()

    companion object {
        /** Until Android had painted it: before that, its memory still shows an older one. */
        val painted = Waits()
        /** Until it was read for the encoder: before that, Android must not paint over it. */
        val read = Waits()
        fun clear() { painted.clear(); read.clear() }
    }
}

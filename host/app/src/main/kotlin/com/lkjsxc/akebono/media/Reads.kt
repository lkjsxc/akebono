package com.lkjsxc.akebono.media

/** How long the graphics chip took to read each picture of the screen for the encoder, in ms: until then Android must not paint over it. */
object Reads {
    private val times = ArrayDeque<Double>()

    @Synchronized fun add(ms: Double) { times.addLast(ms); if (times.size > 3600) times.removeFirst() }

    /** The median and the worst of the last minute or so, or null before the first. */
    @Synchronized fun summary(): Pair<Double, Double>? = if (times.isEmpty()) null else times.sorted().let { it[it.size / 2] to it.last() }

    @Synchronized fun clear() = times.clear()
}

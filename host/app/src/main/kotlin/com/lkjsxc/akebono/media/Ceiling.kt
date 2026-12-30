package com.lkjsxc.akebono.media

/**
 * The most the picture may take of one connection, in Mbit/s. A short round trip says that a viewer is near, not how much its Wi-Fi carries, so this
 * starts moderately, rises while the picture has use for more and nothing waits, and falls as soon as something does. Fed about once a second.
 * [chosen] is what the person set, which then simply holds; WebRTC still sends less when the line carries less.
 */
class Ceiling(private val chosen: Int = 0) {
    var mbps = if (chosen > 0) chosen.toDouble() else START; private set
    private var last: Speed.Reading? = null
    private var quickest = Double.MAX_VALUE
    private var lost = 0L
    private var newlyLost = 0L
    private var sinceSeen = 0L
    private var jammed = -9.0
    private var hold = 0.0
    private var retryAt = 0.0
    private var raised = false
    private var began = Double.MAX_VALUE
    private var lastTrip = 0.0
    private var slow = 0
    private var way: String? = null

    /** All packets the viewer has missed so far, by its own count. */
    fun missed(total: Long) { newlyLost += maxOf(0, total - lost); lost = total }

    /** [free] when the way is direct and costs nothing by the byte. */
    fun next(now: Speed.Reading, free: Boolean): Double {
        val before = last?.takeIf { it.encoder == now.encoder && it.frames <= now.frames && it.packets <= now.packets }
        last = now
        if (now.frames > 0) began = minOf(began, now.atSeconds)
        // Another way has a round trip of its own. Measured against the old one's it would seem jammed for good.
        now.way?.let { if (it != way) { quickest = Double.MAX_VALUE; slow = 0 }; way = it }
        now.roundTripMs?.let {
            quickest = minOf(quickest, it)
            // One late answer is common on Wi-Fi. The same one is read several times, so only a new value is a second one.
            if (it <= quickest + 25) slow = 0 else if (it != lastTrip) slow++
            lastTrip = it
        }
        if (chosen > 0 || before == null) return mbps
        val packets = now.packets - before.packets
        val frames = now.frames - before.frames
        val seconds = now.atSeconds - before.atSeconds
        if (packets <= 0 || frames <= 0 || seconds <= 0) return mbps
        sinceSeen += packets
        val sent = (now.bytes - before.bytes) * 8 / seconds / 1e6
        // WebRTC begins far too slowly and queues the first pictures itself. That says nothing of the network; round trip and loss do.
        val queued = (now.waitSeconds - before.waitSeconds) * 1000 / packets > 20
        val starting = now.atSeconds <= began + STARTING
        val waits = queued && !starting || slow >= 2
        val loses = newlyLost > 20 && newlyLost > sinceSeen / 100
        if (newlyLost > 0) { newlyLost = 0; sinceSeen = 0 }
        val maximum = if (free) MOST else START
        if (waits || loses) {
            // Once for one jam, not again while it drains. A still picture sends little on any line, so that says nothing of what fits.
            val fits = if (now.limit == "bandwidth") minOf(mbps, sent) else mbps
            if (now.atSeconds >= jammed + 2) {
                mbps = maxOf(LEAST, fits * .8)
                // Back off longer only if we tried a higher rate. Otherwise a second queue during
                // the wait could keep restarting a minute's delay even at the lowest rate.
                if (raised || hold == 0.0) {
                    hold = if (hold == 0.0) HOLD else minOf(hold * 2, 64.0)
                    retryAt = now.atSeconds + hold
                    raised = false
                }
            }
            jammed = now.atSeconds
            retryAt = maxOf(retryAt, jammed + HOLD)
        } else if (!queued && now.atSeconds >= retryAt && sent > mbps * .75 && (now.qp - before.qp).toDouble() / frames > FINE) {
            if (mbps < maximum) raised = true
            mbps *= 1.15
        }
        mbps = mbps.coerceAtMost(maximum)
        return mbps
    }

    companion object {
        const val START = 12.0
        const val MOST = 50.0
        private const val LEAST = 3.0
        private const val HOLD = 8.0
        private const val STARTING = 5.0
        /** Quantizer of H.264 and H.265 below which more bits can hardly be seen. */
        private const val FINE = 24.0
    }
}

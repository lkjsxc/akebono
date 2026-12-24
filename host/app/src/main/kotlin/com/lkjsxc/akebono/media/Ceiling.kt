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
    private var calmFrom = 0.0

    /** All packets the viewer has missed so far, by its own count. */
    fun missed(total: Long) { newlyLost += maxOf(0, total - lost); lost = total }

    /** [free] when the way is direct and costs nothing by the byte. */
    fun next(now: Speed.Reading, free: Boolean): Double {
        val before = last?.takeIf { it.encoder == now.encoder && it.frames <= now.frames && it.packets <= now.packets }
        last = now
        now.roundTripMs?.let { quickest = minOf(quickest, it) }
        if (chosen > 0 || before == null) return mbps
        val packets = now.packets - before.packets
        val frames = now.frames - before.frames
        val seconds = now.atSeconds - before.atSeconds
        if (packets <= 0 || frames <= 0 || seconds <= 0) return mbps
        sinceSeen += packets
        val sent = (now.bytes - before.bytes) * 8 / seconds / 1e6
        val waits = (now.waitSeconds - before.waitSeconds) * 1000 / packets > 20 || (now.roundTripMs ?: 0.0) > quickest + 25
        val loses = newlyLost > 20 && newlyLost > sinceSeen / 100
        if (newlyLost > 0) { newlyLost = 0; sinceSeen = 0 }
        if (waits || loses) {
            if (now.atSeconds >= calmFrom - HOLD + 2) mbps = maxOf(LEAST, minOf(mbps, sent) * .8) // Once for one jam, not again while it drains.
            calmFrom = now.atSeconds + HOLD
        } else if (now.atSeconds >= calmFrom && sent > mbps * .75 && (now.qp - before.qp).toDouble() / frames > FINE) mbps *= 1.15
        mbps = mbps.coerceAtMost(if (free) MOST else START)
        return mbps
    }

    companion object {
        const val START = 12.0
        const val MOST = 50.0
        private const val LEAST = 3.0
        private const val HOLD = 8.0
        /** Quantizer of H.264 and H.265 below which more bits can hardly be seen. */
        private const val FINE = 24.0
    }
}

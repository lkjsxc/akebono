package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Ceiling
import com.lkjsxc.akebono.media.Speed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class CeilingTest {
    private var second = 0
    private var bytes = 0L
    private var wait = 0.0
    private var qp = 0L
    /** One second in which [mbps] left with [each] ms of waiting for a packet. */
    private fun Ceiling.second(mbps: Double, rtt: Double = 4.0, each: Double = 1.0, kind: Int = 30, free: Boolean = true, limit: String = "bandwidth"): Double {
        second++; bytes += (mbps * 1e6 / 8).toLong(); wait += each; qp += 60L * kind
        return next(Speed.Reading("H264", "c2.a", true, 2560, 1600, second * 60L, 0.0, 60.0, rtt, false, limit = limit, bytes = bytes, packets = second * 1000L, waitSeconds = wait, qp = qp, atSeconds = second.toDouble()), free)
    }

    @Test fun aCalmLineRisesToTheMostAndNoFurther() {
        val c = Ceiling()
        repeat(30) { c.second(c.mbps) }
        assertEquals(50.0, c.mbps, 0.0)
    }

    @Test fun aGoodPictureAsksForNoMore() {
        val c = Ceiling()
        repeat(30) { c.second(c.mbps, kind = 20) }
        assertEquals(12.0, c.mbps, 0.0)
    }

    @Test fun aLineThatFillsUpIsRelievedAndSettles() {
        val c = Ceiling()
        // A line of 20: whatever is above that waits in it.
        val all = (1..120).map { c.second(minOf(c.mbps, 20.0), rtt = if (c.mbps > 20) 60.0 + it % 3 else 4.0) }
        assertTrue("$all", all.drop(20).all { it in 12.0..25.0 })
        assertTrue("$all", all.zipWithNext().count { (a, b) -> b < a } <= 4)
    }

    @Test fun anotherQueueBeforeWeTryForMoreCannotDoubleTheWait() {
        val c = Ceiling()
        repeat(6) { c.second(3.0) }
        // Two separate queues five seconds apart, then an open line. Neither followed a raise.
        c.second(3.0, each = 33.0)
        repeat(4) { c.second(3.0) }
        c.second(3.0, each = 22.1)
        repeat(7) { assertEquals(3.0, c.second(3.0), 0.0) }
        assertEquals(3.45, c.second(3.0), .01)

        // This time the raise failed. A later queue must neither cancel nor restart the longer wait.
        c.second(3.0, each = 33.0)
        repeat(4) { c.second(3.0) }
        c.second(3.0, each = 22.1)
        repeat(10) { assertEquals(3.0, c.second(3.0), 0.0) }
        assertEquals(3.45, c.second(3.0), .01)
    }

    @Test fun oneJamCountsOnce() {
        val c = Ceiling()
        repeat(12) { c.second(c.mbps) }
        val high = c.mbps
        repeat(2) { c.second(c.mbps, each = 80.0) }
        assertEquals(high * .8, c.mbps, .01)
    }

    @Test fun lossCountsToo() {
        val c = Ceiling()
        repeat(12) { c.second(c.mbps) }
        val high = c.mbps
        c.missed(500); c.second(c.mbps)
        assertTrue(c.mbps < high)
    }

    @Test fun aRelayOrMeteredNetworkStaysModerate() {
        val c = Ceiling()
        repeat(30) { c.second(c.mbps, free = false) }
        assertEquals(12.0, c.mbps, 0.0)
    }

    @Test fun whatWasChosenHolds() {
        val c = Ceiling(8)
        repeat(10) { c.second(8.0, rtt = 90.0, each = 90.0) }
        assertEquals(8.0, c.mbps, 0.0)
    }

    @Test fun whatWebRtcQueuesAtTheStartIsNoJam() {
        val c = Ceiling()
        // As measured on a line with 2 ms: 143, 236, 350 and 160 ms a packet, then nothing.
        for (each in listOf(143.0, 236.0, 350.0, 160.0)) assertEquals(12.0, c.second(9.0, each = each), 0.0)
        repeat(4) { c.second(c.mbps) }
        assertTrue("${c.mbps}", c.mbps > 12)
    }

    @Test fun oneLateAnswerIsNoJamAndTwoAre() {
        val c = Ceiling()
        repeat(6) { c.second(1.0) }
        repeat(3) { c.second(1.0, rtt = 80.0) }
        assertEquals(12.0, c.mbps, 0.0)
        c.second(1.0, rtt = 90.0, limit = "none")
        assertEquals(9.6, c.mbps, .01)
    }

    @Test fun anotherWayWithALongerRoundTripIsNoJam() {
        val c = Ceiling()
        var bytes = 0L
        fun one(at: Int, way: String, rtt: Double, mbps: Double) {
            bytes += (mbps * 1e6 / 8).toLong()
            val rows = listOf(
                RTCStats(0, "outbound-rtp", "V", mapOf("kind" to "video", "framesEncoded" to at * 60L, "packetsSent" to at * 1000L, "bytesSent" to bytes,
                    "totalPacketSendDelay" to at * 1.0, "qpSum" to at * 1800L, "qualityLimitationReason" to "bandwidth")),
                RTCStats(0, "transport", "T", mapOf("selectedCandidatePairId" to way)),
                RTCStats(0, "candidate-pair", way, mapOf("currentRoundTripTime" to rtt / 1000)),
            )
            c.next(Speed.reading(RTCStatsReport(at * 1_000_000L, rows.associateBy { it.id }))!!, true)
        }
        for (at in 1..10) one(at, "home", 4.0, c.mbps)
        // Both ends find each other through the internet instead. WebRTC starts small there, and the line then carries whatever is asked.
        for (at in 11..14) one(at, "outside", 45.0 + at % 3, 1.0)
        for (at in 15..90) one(at, "outside", 45.0 + at % 3, c.mbps)
        assertEquals(50.0, c.mbps, 0.0)
    }
}

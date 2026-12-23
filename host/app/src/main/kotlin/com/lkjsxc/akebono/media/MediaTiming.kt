package com.lkjsxc.akebono.media

import org.json.JSONObject
import org.webrtc.RTCStatsReport

/**
 * Local monotonic intervals for DelayActivity. No screen contents, coordinates,
 * addresses or clock offsets. One outstanding tap, as in the viewer's test.
 */
object MediaTiming {
    @Volatile var testing = false
        private set
    private var owner: Any? = null
    private var id = 0
    private var received = 0L
    private var touched = 0L
    private var drawn = 0L
    private var captured = 0L

    @Synchronized fun testing(enabled: Boolean) {
        owner = null
        testing = enabled
    }

    @Synchronized fun down(session: Any, number: Int, at: Long) {
        if (!testing) return
        owner = session
        id = number
        received = at
        touched = 0L
        drawn = 0L
        captured = 0L
    }

    @Synchronized fun touch() {
        if (touched == 0L) touched = System.nanoTime()
    }

    @Synchronized fun draw() {
        if (touched != 0L && drawn == 0L) drawn = System.nanoTime()
    }

    @Synchronized fun capture() {
        if (drawn != 0L && captured == 0L) captured = System.nanoTime()
    }

    @Synchronized fun sample(session: Any, origin: Long): JSONObject? {
        if (session !== owner || captured == 0L) return null
        return JSONObject().put("i", id).put("receivedMs", (received - origin) / 1e6)
            .put("inputMs", (touched - received) / 1e6)
            .put("drawMs", (drawn - touched) / 1e6)
            .put("firstCaptureMs", (captured - drawn) / 1e6)
    }

    // RTCStats also contains ICE addresses, certificate data and identifiers.
    // Only transmit these performance counters.
    private val fields = listOf(
        "encoderImplementation", "powerEfficientEncoder", "frameWidth", "frameHeight",
        "framesPerSecond", "framesEncoded", "framesSent", "keyFramesEncoded", "totalEncodeTime",
        "packetsSent", "totalPacketSendDelay", "bytesSent", "targetBitrate", "qualityLimitationReason",
        "nackCount", "pliCount", "retransmittedPacketsSent",
    )

    fun outbound(report: RTCStatsReport): JSONObject {
        val rows = report.statsMap
        val video = rows.values.firstOrNull { it.type == "outbound-rtp" && it.members["kind"] == "video" }
            ?.members ?: return JSONObject()
        val result = JSONObject()
        for (key in fields) result.put(key, video[key])
        return result.put("codec", rows[video["codecId"]]?.members?.get("mimeType"))
    }
}

package com.lkjsxc.akebono.media

import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.RTCStatsReport

/** How fast one connection was, by this device's own clock. It is kept on the device and sent nowhere. */
class Speed {
    /** Totals and current values, as WebRTC counts them. */
    data class Reading(val codec: String, val encoder: String, val hardware: Boolean?, val width: Long, val height: Long,
        val frames: Long, val encodeSeconds: Double, val perSecond: Double, val roundTripMs: Double?, val relayed: Boolean,
        /** H.264's kind as negotiated, and what WebRTC says holds the picture back. */
        val kind: String? = null, val limit: String? = null,
        val bytes: Long = 0, val packets: Long = 0, val waitSeconds: Double = 0.0, val qp: Long = 0, val atSeconds: Double = 0.0)

    private var last: Reading? = null
    private val encode = mutableListOf<Double>()
    private val roundTrip = mutableListOf<Double>()
    private val rate = mutableListOf<Double>()
    private val wait = mutableListOf<Double>()
    private val qp = mutableListOf<Double>()
    private var perSecond = 0.0
    private var viewer: JSONObject? = null
    /** The encoder sent pictures out of their order. */
    var disorder = false

    /** What the viewer measured on its side. It comes from outside, so only these numbers and short words are kept. */
    fun seen(said: JSONObject) {
        val kept = JSONObject()
        for (key in listOf("frames", "dropped", "freezes", "lost", "bufferMs", "decodeMs", "perSecond", "hardware", "keys", "back")) {
            said.opt(key)?.let { if (it is Boolean || (it is Number && it.toDouble().isFinite())) kept.put(key, it) }
        }
        said.optString("decoder").filter { it.isLetterOrDigit() || it in " .()-_" }.take(60).let { if (it.isNotEmpty()) kept.put("decoder", it) }
        viewer = kept
    }

    fun add(next: Reading) {
        // A changed encoder starts its own totals.
        val before = last?.takeIf { it.encoder == next.encoder && it.frames <= next.frames }
        val frames = next.frames - (before?.frames ?: 0)
        if (frames > 0) encode += (next.encodeSeconds - (before?.encodeSeconds ?: 0.0)) * 1000 / frames
        if (before != null) {
            val seconds = next.atSeconds - before.atSeconds
            if (frames > 0 && seconds > 0) rate += (next.bytes - before.bytes) * 8 / seconds / 1e6
            if (frames > 0) qp += (next.qp - before.qp).toDouble() / frames
            if (next.packets > before.packets) wait += (next.waitSeconds - before.waitSeconds) * 1000 / (next.packets - before.packets)
        }
        next.roundTripMs?.let { roundTrip += it }
        perSecond = maxOf(perSecond, next.perSecond)
        last = next
    }

    /** Null until a picture was sent. Times are the median and the worst of the readings. */
    fun result(): JSONObject? {
        val end = last ?: return null
        if (encode.isEmpty()) return null
        fun tenth(value: Double) = Math.round(value * 10) / 10.0
        fun middle(values: List<Double>) = if (values.isEmpty()) null else tenth(median(values))
        return JSONObject().put("codec", end.codec).put("encoder", end.encoder).put("hardware", end.hardware)
            .put("width", end.width).put("height", end.height).put("framesPerSecond", Math.round(perSecond))
            .put("encodeMs", tenth(median(encode))).put("encodeWorstMs", tenth(encode.max()))
            .put("roundTripMs", middle(roundTrip)).put("relayed", end.relayed)
            .put("kind", end.kind).put("limitedBy", end.limit)
            .put("mbps", middle(rate)).put("sendWaitMs", middle(wait)).put("qp", middle(qp)).put("viewer", viewer).put("disorder", disorder)
            .put("readMs", Reads.summary()?.first?.let(::tenth)).put("readWorstMs", Reads.summary()?.second?.let(::tenth))
    }

    private fun median(values: List<Double>) = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    companion object {
        private const val KEPT = 20

        fun reading(report: RTCStatsReport): Reading? {
            val rows = report.statsMap
            val video = rows.values.firstOrNull { it.type == "outbound-rtp" && it.members["kind"] == "video" }?.members ?: return null
            fun number(key: String) = (video[key] as? Number)
            val pair = rows.values.firstOrNull { it.type == "transport" }?.let { rows[it.members["selectedCandidatePairId"]] }?.members
            val ends = listOf("localCandidateId", "remoteCandidateId").map { rows[pair?.get(it)]?.members?.get("candidateType") }
            return Reading(
                (rows[video["codecId"]]?.members?.get("mimeType") as? String)?.substringAfter('/') ?: "",
                video["encoderImplementation"] as? String ?: "", video["powerEfficientEncoder"] as? Boolean,
                number("frameWidth")?.toLong() ?: 0, number("frameHeight")?.toLong() ?: 0,
                number("framesEncoded")?.toLong() ?: 0, number("totalEncodeTime")?.toDouble() ?: 0.0,
                number("framesPerSecond")?.toDouble() ?: 0.0,
                (pair?.get("currentRoundTripTime") as? Number)?.let { it.toDouble() * 1000 }, "relay" in ends,
                Regex("profile-level-id=(\\w+)").find(rows[video["codecId"]]?.members?.get("sdpFmtpLine") as? String ?: "")?.groupValues?.get(1),
                video["qualityLimitationReason"] as? String, number("bytesSent")?.toLong() ?: 0, number("packetsSent")?.toLong() ?: 0,
                number("totalPacketSendDelay")?.toDouble() ?: 0.0, number("qpSum")?.toLong() ?: 0, report.timestampUs / 1e6,
            )
        }

        /** Newest first. */
        fun keep(all: JSONArray, one: JSONObject) = JSONArray().put(one).also { kept ->
            for (i in 0 until minOf(all.length(), KEPT - 1)) kept.put(all.get(i))
        }
    }
}

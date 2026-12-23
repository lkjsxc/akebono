package com.lkjsxc.akebono.media

import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.RTCStatsReport

/** How fast one connection was, by this device's own clock. It is kept on the device and sent nowhere. */
class Speed {
    /** Totals and current values, as WebRTC counts them. */
    data class Reading(val codec: String, val encoder: String, val hardware: Boolean?, val width: Long, val height: Long,
        val frames: Long, val encodeSeconds: Double, val perSecond: Double, val roundTripMs: Double?, val relayed: Boolean)

    private var last: Reading? = null
    private val encode = mutableListOf<Double>()
    private val roundTrip = mutableListOf<Double>()
    private var perSecond = 0.0

    fun add(next: Reading) {
        // A changed encoder starts its own totals.
        val before = last?.takeIf { it.encoder == next.encoder && it.frames <= next.frames }
        val frames = next.frames - (before?.frames ?: 0)
        if (frames > 0) encode += (next.encodeSeconds - (before?.encodeSeconds ?: 0.0)) * 1000 / frames
        next.roundTripMs?.let { roundTrip += it }
        perSecond = maxOf(perSecond, next.perSecond)
        last = next
    }

    /** Null until a picture was sent. Times are the median and the worst of the readings. */
    fun result(): JSONObject? {
        val end = last ?: return null
        if (encode.isEmpty()) return null
        fun tenth(value: Double) = Math.round(value * 10) / 10.0
        return JSONObject().put("codec", end.codec).put("encoder", end.encoder).put("hardware", end.hardware)
            .put("width", end.width).put("height", end.height).put("framesPerSecond", Math.round(perSecond))
            .put("encodeMs", tenth(median(encode))).put("encodeWorstMs", tenth(encode.max()))
            .put("roundTripMs", if (roundTrip.isEmpty()) null else tenth(median(roundTrip))).put("relayed", end.relayed)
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
            )
        }

        /** Newest first. */
        fun keep(all: JSONArray, one: JSONObject) = JSONArray().put(one).also { kept ->
            for (i in 0 until minOf(all.length(), KEPT - 1)) kept.put(all.get(i))
        }
    }
}

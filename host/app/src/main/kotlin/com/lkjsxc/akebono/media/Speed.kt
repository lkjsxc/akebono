package com.lkjsxc.akebono.media

import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.RTCStatsReport

/** How fast one connection was, by this device's own clock. It is kept on the device; only [flow] goes to the viewer. */
class Speed {
    /** Totals and current values, as WebRTC counts them. */
    data class Reading(val codec: String, val encoder: String, val hardware: Boolean?, val width: Long, val height: Long,
        val frames: Long, val encodeSeconds: Double, val perSecond: Double, val roundTripMs: Double?, val relayed: Boolean,
        /** H.264's kind as negotiated, and what WebRTC says holds the picture back. */
        val kind: String? = null, val limit: String? = null,
        val bytes: Long = 0, val packets: Long = 0, val waitSeconds: Double = 0.0, val qp: Long = 0, val atSeconds: Double = 0.0,
        /** Which pair of addresses carries it. */
        val way: String? = null)

    private var last: Reading? = null
    private var sized: Reading? = null
    private var index = 0
    private val encode = mutableListOf<Double>()
    private val roundTrip = mutableListOf<Double>()
    private val rate = mutableListOf<Double>()
    private val wait = mutableListOf<Double>()
    private val qp = mutableListOf<Double>()
    private var perSecond = 0.0
    private var viewer: JSONObject? = null
    /** The last second in numbers, for the viewer's readout (web/flow.js), or null where there is none. */
    var flow: JSONObject? = null
        private set
    /** The encoder sent pictures out of their order. */
    var disorder = false
    /** Second by second, the last two minutes: from the screen and sent, and shown by the viewer. */
    private val seconds = ArrayDeque<String>()
    private val shown = ArrayDeque<String>()

    private fun ArrayDeque<String>.keep(one: String) { addLast(one); if (size > 120) removeFirst() }

    /** What the viewer measured on its side. It comes from outside, so only these numbers and short words are kept. */
    fun seen(said: JSONObject) {
        val kept = JSONObject()
        for (key in listOf("frames", "dropped", "freezes", "lost", "bufferMs", "decodeMs", "perSecond", "hardware", "keys", "back", "delayMs")) {
            said.opt(key)?.let { if (it is Boolean || (it is Number && it.toDouble().isFinite())) kept.put(key, it) }
        }
        said.optString("decoder").filter { it.isLetterOrDigit() || it in " .()-_" }.take(60).let { if (it.isNotEmpty()) kept.put("decoder", it) }
        viewer = kept
        // The first three describe decoder cadence. Optional interval counters follow (web/timing.js).
        val each = said.optJSONArray("each") ?: return
        for (i in 0 until minOf(each.length(), 10)) {
            val row = each.optJSONArray(i) ?: continue
            val numbers = (0 until 10).map { (row.opt(it) as? Number)?.toDouble()?.takeIf { n -> n in 0.0..1e9 } }
            if (numbers.take(3).all { it != null }) shown.keep(numbers.joinToString("/") { it?.let(Math::round)?.toString() ?: "-" })
        }
    }

    /** [captured] is how the pictures came from the screen since the last time, see [Pace]. */
    fun add(next: Reading, captured: Pace.Sample? = null) {
        // A changed encoder starts its own totals.
        val before = last?.takeIf { it.encoder == next.encoder && it.frames <= next.frames }
        val frames = next.frames - (before?.frames ?: 0)
        if (next.width > 0 && next.height > 0) sized = next
        flow = if (before == null || captured == null) null else JSONObject().put("k", "flow")
            .put("index", ++index).put("screen", captured.count).put("sent", frames).put("limit", next.limit).apply {
                if (frames > 0) put("encodeMs", Math.round((next.encodeSeconds - before.encodeSeconds) * 10000 / frames) / 10.0)
                if (next.packets > before.packets) put("waitMs", Math.round((next.waitSeconds - before.waitSeconds) * 10000 / (next.packets - before.packets)) / 10.0)
            }
        if (frames > 0) encode += (next.encodeSeconds - (before?.encodeSeconds ?: 0.0)) * 1000 / frames
        if (before != null) {
            val seconds = next.atSeconds - before.atSeconds
            if (captured != null) with(captured) {
                val size = if (next.width > 0 && next.height > 0) "${next.width}x${next.height}" else "-"
                this@Speed.seconds.keep(listOf(index, Math.round(seconds * 1000), count, gapMs, sourceGapMs, ageMs, heldMs, paintMs,
                    repeats, selected, frames, flow?.opt("encodeMs") ?: "-", flow?.opt("waitMs") ?: "-", size).joinToString("/"))
            }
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
            // WebRTC may stop reporting size on a still screen. Keep the last complete pair, or zero if none was ever reported.
            .put("width", sized?.width ?: 0).put("height", sized?.height ?: 0).put("framesPerSecond", Math.round(perSecond))
            .put("encodeMs", tenth(median(encode))).put("encodeWorstMs", tenth(encode.max()))
            .put("roundTripMs", middle(roundTrip)).put("relayed", end.relayed)
            .put("kind", end.kind).put("limitedBy", end.limit)
            .put("mbps", middle(rate)).put("sendWaitMs", middle(wait)).put("qp", middle(qp)).put("viewer", viewer).put("disorder", disorder)
            .put("paintMs", Waits.painted.summary()?.first?.let(::tenth)).put("paintWorstMs", Waits.painted.summary()?.second?.let(::tenth))
            .put("readMs", Waits.read.summary()?.first?.let(::tenth)).put("readWorstMs", Waits.read.summary()?.second?.let(::tenth))
            .put("perSecond: index/ms/callbacks/max gap ms/max source gap ms/age ms/max held ms/max paint ms/repeats/selected/encoded/encode ms/send wait ms/size", seconds.joinToString(" "))
            .put("perSecond at the viewer: decoded/mean gap ms/spread ms/latest index/ms/all packets/video received/presented/freezes/dropped", shown.joinToString(" "))
    }

    private fun median(values: List<Double>) = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    companion object {
        private const val KEPT = 20

        fun reading(report: RTCStatsReport): Reading? {
            val rows = report.statsMap
            val video = rows.values.firstOrNull { it.type == "outbound-rtp" && it.members["kind"] == "video" }?.members ?: return null
            fun number(key: String) = (video[key] as? Number)
            val way = rows.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId") as? String
            val pair = rows[way]?.members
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
                number("totalPacketSendDelay")?.toDouble() ?: 0.0, number("qpSum")?.toLong() ?: 0, report.timestampUs / 1e6, way,
            )
        }

        /** Newest first. */
        fun keep(all: JSONArray, one: JSONObject) = JSONArray().put(one).also { kept ->
            for (i in 0 until minOf(all.length(), KEPT - 1)) kept.put(all.get(i))
        }
    }
}

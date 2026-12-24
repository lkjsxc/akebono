package com.lkjsxc.akebono.media

import android.media.MediaCodecList

/**
 * Which codec carries the picture. The sender uses the first one in the viewer's offer that both ends know, and
 * browsers offer VP8 first, which many phones can encode only in software. So the offer is reordered here.
 */
object Codecs {
    // H.265 first: at 30 Mbit/s it is as close to a moving game as H.264 at 50. Browsers offer it only when they decode it in hardware. Then H.264, which
    // nearly every device encodes in hardware and nearly every browser decodes.
    private val order = listOf("H265", "H264", "AV1", "VP9", "VP8")

    /**
     * The kinds of H.264, best first, as the first four digits of profile-level-id: High (constrained, plain, and inside 4:4:4, whose decoders read plain
     * High too), Main, Baseline. Browsers name Baseline first, and it needs clearly more bits for the same picture.
     */
    private val profiles = listOf("640c", "6400", "f400", "4d00", "42e0", "4200")

    /** The offer with what this device encodes in [hardware] first. Everything else keeps its place behind, as the fallback. */
    fun prefer(offer: String, hardware: Collection<String>): String {
        val first = order.filter { it in hardware }
        val lines = offer.split("\r\n").toMutableList()
        val at = lines.indexOfFirst { it.startsWith("m=video ") }
        if (at < 0 || first.isEmpty()) return offer
        val names = lines.drop(at + 1).takeWhile { !it.startsWith("m=") }.filter { it.startsWith("a=rtpmap:") }
            .associate { it.removePrefix("a=rtpmap:").substringBefore(' ') to it.substringAfter(' ').substringBefore('/').uppercase() }
        val settings = lines.drop(at + 1).takeWhile { !it.startsWith("m=") }.filter { it.startsWith("a=fmtp:") }
            .associate { it.removePrefix("a=fmtp:").substringBefore(' ') to it.substringAfter(' ').lowercase() }
        fun profile(type: String): Int {
            if (names[type] != "H264" || "H264" !in first) return 0
            val text = settings[type] ?: return profiles.size
            // Without packetization-mode=1 every picture has to be cut into slices as small as a packet.
            val split = if ("packetization-mode=1" in text) 0 else profiles.size
            return split + profiles.indexOf(text.substringAfter("profile-level-id=", "").take(4)).let { if (it < 0) profiles.size else it }
        }
        val words = lines[at].split(' ')
        val types = words.drop(3).sortedWith(compareBy({ type -> first.indexOf(names[type]).let { if (it < 0) first.size else it } }, ::profile))
        lines[at] = (words.take(3) + types).joinToString(" ")
        return lines.joinToString("\r\n")
    }

    /** Whether the encoders that will most likely be used keep [fps] pictures a second in a size, by their own account. In software, up to 1600. */
    fun able(hardware: Collection<String>, fps: Int): (Int, Int) -> Boolean {
        val types = mapOf("H264" to "avc", "H265" to "hevc", "AV1" to "av01", "VP9" to "x-vnd.on2.vp9", "VP8" to "x-vnd.on2.vp8")
        // The size is chosen before a viewer says whether it knows H.265, so it has to suit H.264 too.
        val likely = listOf("H265", "H264").filter { it in hardware }.ifEmpty { order.filter { it in hardware }.take(1) }.map { "video/${types[it]}" }
        val sizes = likely.mapNotNull { type ->
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .firstOrNull { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t -> t.equals(type, true) } }
                ?.getCapabilitiesForType(type)?.videoCapabilities
        }
        return { x, y -> if (sizes.isEmpty()) maxOf(x, y) <= 1600 else sizes.all { it.areSizeAndRateSupported(x, y, fps.toDouble()) } }
    }
}

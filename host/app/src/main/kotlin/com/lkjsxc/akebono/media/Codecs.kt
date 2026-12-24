package com.lkjsxc.akebono.media

import android.media.MediaCodecList

/**
 * Which codec carries the picture. The sender uses the first one in the viewer's offer that both ends know, and
 * browsers offer VP8 first, which many phones can encode only in software. So the offer is reordered here.
 */
object Codecs {
    // H.264 first: nearly every device encodes it in hardware and nearly every browser decodes it so.
    private val order = listOf("H264", "H265", "AV1", "VP9", "VP8")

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

    /** Whether the encoder that will most likely be used keeps 60 pictures a second in a size, by its own account. In software, up to 1600. */
    fun able(hardware: Collection<String>): (Int, Int) -> Boolean {
        val type = mapOf("H264" to "avc", "H265" to "hevc", "AV1" to "av01", "VP9" to "x-vnd.on2.vp9", "VP8" to "x-vnd.on2.vp8")[order.firstOrNull { it in hardware }]
        val sizes = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t -> t.equals("video/$type", true) } }
            ?.getCapabilitiesForType("video/$type")?.videoCapabilities
        return { x, y -> sizes?.areSizeAndRateSupported(x, y, 60.0) ?: (maxOf(x, y) <= 1600) }
    }
}

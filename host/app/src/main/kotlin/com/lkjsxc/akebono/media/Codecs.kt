package com.lkjsxc.akebono.media

/**
 * Which codec carries the picture. The sender uses the first one in the viewer's offer that both ends know, and
 * browsers offer VP8 first, which many phones can encode only in software. So the offer is reordered here.
 */
object Codecs {
    // H.264 first: nearly every device encodes it in hardware and nearly every browser decodes it so.
    private val order = listOf("H264", "H265", "AV1", "VP9", "VP8")

    /** The offer with what this device encodes in [hardware] first. Everything else keeps its place behind, as the fallback. */
    fun prefer(offer: String, hardware: Collection<String>): String {
        val first = order.filter { it in hardware }
        val lines = offer.split("\r\n").toMutableList()
        val at = lines.indexOfFirst { it.startsWith("m=video ") }
        if (at < 0 || first.isEmpty()) return offer
        val names = lines.drop(at + 1).takeWhile { !it.startsWith("m=") }.filter { it.startsWith("a=rtpmap:") }
            .associate { it.removePrefix("a=rtpmap:").substringBefore(' ') to it.substringAfter(' ').substringBefore('/').uppercase() }
        val words = lines[at].split(' ')
        val types = words.drop(3).sortedBy { type -> first.indexOf(names[type]).let { if (it < 0) first.size else it } }
        lines[at] = (words.take(3) + types).joinToString(" ")
        return lines.joinToString("\r\n")
    }
}

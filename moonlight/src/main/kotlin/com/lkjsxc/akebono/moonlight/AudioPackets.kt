package com.lkjsxc.akebono.moonlight

import java.nio.ByteBuffer

/** Wraps Opus packets of equal size for the client; every fourth is followed by two parity packets. */
internal class AudioPackets(private val key: ByteArray?, private val keyId: Int, private val packetMs: Int) {
    private var sequence = 0
    private val group = ArrayList<ByteArray>(4)

    fun wrap(opus: ByteArray): List<ByteArray> {
        // The client builds the IV from the 16-bit number in the packet, so it starts again with that number.
        val body = if (key == null) opus else Crypto.cbc(key, ByteBuffer.allocate(16).putInt(keyId + (sequence and 0xffff)).array(), opus)
        val out = arrayListOf(rtp(97, sequence, sequence * packetMs, body.size).put(body).array())
        group += body
        if (group.size == 4) {
            val base = sequence - 3
            Fec.audio.parity(group, body.size).forEachIndexed { i, parity ->
                out += rtp(127, sequence + 1 + i, 0, 12 + parity.size)
                    .put(i.toByte()).put(97).putShort(base.toShort()).putInt(base * packetMs).putInt(0).put(parity).array()
            }
            group.clear()
        }
        sequence++
        return out
    }

    private fun rtp(type: Int, number: Int, time: Int, size: Int) =
        ByteBuffer.allocate(12 + size).put(0x80.toByte()).put(type.toByte()).putShort(number.toShort()).putInt(time).putInt(0)
}

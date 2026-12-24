package com.lkjsxc.akebono.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Cuts encoded frames into the client's video packets and adds parity. */
internal class VideoPackets(private val packetSize: Int, private val fecPercent: Int, private val minParity: Int) {
    private val payload = packetSize - 16
    private var sequence = 0
    private var frameIndex = 1

    fun split(frame: ByteArray, key: Boolean): List<ByteArray> {
        val total = frame.size + 8
        val count = (total + payload - 1) / payload
        val lead = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .put(1).putShort(0).put(if (key) 2 else 1).putShort((total - (count - 1) * payload).toShort()).array()
        val blocks = if (count > 90) 3 else 1
        val perBlock = (count + blocks - 1) / blocks
        // Data and parity of one block must fit in 255 shards.
        val out = ArrayList<ByteArray>(count + count * fecPercent / 100 + 2 * blocks)
        for (block in 0 until blocks) {
            val first = block * perBlock
            val data = minOf(perBlock, count - first)
            var parity = maxOf((data * fecPercent + 99) / 100, minParity)
            if (fecPercent == 0 || data + parity > 255) parity = 0
            // The client gets the parity count back from this by rounding up, so it is rounded down here.
            val percent = if (parity == 0) 0 else maxOf(fecPercent, 100 * parity / data)
            val packets = (0 until data).map { i ->
                val n = first + i
                val packet = ByteArray(packetSize + 16)
                val flags = 1 or (if (n == 0) 4 else 0) or (if (n == count - 1) 2 else 0)
                header(packet, i, data, percent, block, blocks, flags)
                val from = n * payload - 8
                if (n == 0) {
                    lead.copyInto(packet, 32)
                    frame.copyInto(packet, 40, 0, minOf(frame.size, payload - 8))
                } else frame.copyInto(packet, 32, from, minOf(frame.size, from + payload))
                packet
            }
            out += packets
            if (parity > 0) Fec(data, parity).parity(packets, packetSize + 16).forEachIndexed { j, packet ->
                header(packet, data + j, data, percent, block, blocks, null)
                out += packet
            }
            sequence += data + parity
        }
        frameIndex++
        return out
    }

    private fun header(packet: ByteArray, shard: Int, data: Int, percent: Int, block: Int, blocks: Int, flags: Int?) {
        val number = sequence + shard
        ByteBuffer.wrap(packet).apply {
            put(0, 0x90.toByte())
            putShort(2, number.toShort())
            order(ByteOrder.LITTLE_ENDIAN)
            if (flags != null) {
                putInt(16, number shl 8)
                put(24, flags.toByte())
            }
            putInt(20, frameIndex)
            put(26, 0x10)
            put(27, ((block shl 4) or ((blocks - 1) shl 6)).toByte())
            putInt(28, (shard shl 12) or (data shl 22) or (percent shl 4))
        }
    }
}

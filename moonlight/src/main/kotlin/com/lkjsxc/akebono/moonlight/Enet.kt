package com.lkjsxc.akebono.moonlight

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * The part of the ENet protocol one Moonlight client needs: a single peer, ordered
 * reliable messages both ways, and unreliable ones from the client.
 */
internal class Enet(
    private val socket: DatagramSocket,
    private val allowed: InetAddress,
    private val connectData: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onConnected()
        fun onMessage(data: ByteArray)
        /** The client left or stopped answering. */
        fun onGone()
    }

    private class Sent(val datagram: ByteArray, var at: Long, var tries: Int = 0)
    /** [newest] is the last message delivered: its reliable number, then its unreliable one. */
    private class Channel { var next = 1; var newest = 0; val waiting = HashMap<Int, ByteArray>() }

    private var peer: InetSocketAddress? = null
    private var connectId = 0
    private var remoteId = 0
    private val channels = HashMap<Int, Channel>()
    private val outgoing = HashMap<Int, Int>()
    private val unacknowledged = LinkedHashMap<Int, Sent>()
    private var heard = 0L
    @Volatile private var open = true

    fun run() {
        socket.soTimeout = 50
        val buffer = ByteArray(4096)
        heard = now()
        while (open) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
                if (packet.address == allowed) synchronized(this) { read(packet) }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (e: java.io.IOException) {
                if (open) Log.info("control: ${e.message}")
                break
            } catch (e: RuntimeException) {
                Log.info("control: bad datagram (${e.javaClass.simpleName})")
            }
            resend()
            if (now() - heard > 10_000) { Log.info("control: client silent"); break }
        }
        open = false
        listener.onGone()
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun read(packet: DatagramPacket) {
        val from = packet.socketAddress as InetSocketAddress
        val b = ByteBuffer.wrap(packet.data, 0, packet.length)
        val head = b.short.toInt() and 0xffff
        if (head and 0x4000 != 0) return // compressed: never negotiated
        val time = if (head and 0x8000 != 0) b.short.toInt() and 0xffff else 0
        if (peer != null && from != peer) return
        val acks = ArrayList<ByteArray>()
        val ready = ArrayList<ByteArray>()
        var connected = false
        var left = false
        commands@ while (b.remaining() >= 4) {
            val command = b.get().toInt() and 0xff
            val channel = b.get().toInt() and 0xff
            val number = b.short.toInt() and 0xffff
            if (command and 15 != 2 && peer == null) return
            var accepted = true
            when (command and 15) {
                1 -> { val got = b.short.toInt() and 0xffff; b.short; unacknowledged.remove(channel shl 16 or got) }
                2 -> connected = connect(b, from) || return
                4 -> { b.int; left = true }
                5 -> Unit
                6 -> {
                    val data = ByteArray(b.short.toInt() and 0xffff).also(b::get)
                    val line = channels.getOrPut(channel) { Channel() }
                    val ahead = (number - line.next) and 0xffff
                    if (ahead < 512) line.waiting[number] = data
                    else if (ahead < 0x8000) accepted = false // too far ahead to keep: let it be sent again
                    while (true) { ready += line.waiting.remove(line.next) ?: break; line.next = (line.next + 1) and 0xffff }
                    val passed = (line.next - 1) shl 16
                    if (passed - line.newest > 0) line.newest = passed
                }
                7 -> {
                    val order = number shl 16 or (b.short.toInt() and 0xffff)
                    val data = ByteArray(b.short.toInt() and 0xffff).also(b::get)
                    val line = channels.getOrPut(channel) { Channel() }
                    // Late or repeated: something newer has already been delivered.
                    if (order - line.newest > 0) { line.newest = order; ready += data }
                }
                9 -> { b.short; ready += ByteArray(b.short.toInt() and 0xffff).also(b::get) }
                10 -> { b.int; b.int }
                11 -> { b.int; b.int; b.int }
                else -> break@commands // fragments: no control message is that long
            }
            if (command and 0x80 != 0 && accepted) acks += ByteBuffer.allocate(8).put(1).put(channel.toByte())
                .putShort(number.toShort()).putShort(number.toShort()).putShort(time.toShort()).array()
        }
        heard = now()
        if (acks.isNotEmpty()) send(ByteBuffer.allocate(2 + acks.size * 8).putShort(remoteId.toShort()).apply { acks.forEach(::put) }.array())
        if (connected) listener.onConnected()
        ready.forEach(listener::onMessage)
        if (left) open = false
    }

    private fun connect(b: ByteBuffer, from: InetSocketAddress): Boolean {
        val id = b.short.toInt() and 0xffff
        b.short // session numbers: both sides start at zero here
        val limits = IntArray(8) { b.int } // mtu, window, channels, bandwidth in and out, three throttle values
        val connection = b.int
        val data = b.int
        if (peer != null) return false // a repeated request; the answer is being resent
        if (data != connectData) { Log.info("control: refused a connection without this session's number"); return false }
        peer = from
        connectId = connection
        remoteId = id and 0xfff
        limits[0] = limits[0].coerceIn(576, 1400)
        limits[1] = limits[1].coerceIn(4096, 65536)
        limits[2] = limits[2].coerceIn(1, 255)
        reliable(0xff, 3, ByteBuffer.allocate(40).putShort(0).putShort(0).apply { limits.forEach(::putInt) }.putInt(connectId).array())
        return true
    }

    @Synchronized fun send(channel: Int, message: ByteArray) {
        if (peer != null) reliable(channel, 6, ByteBuffer.allocate(2 + message.size).putShort(message.size.toShort()).put(message).array())
    }

    private fun reliable(channel: Int, command: Int, body: ByteArray) {
        val number = ((outgoing[channel] ?: 0) + 1) and 0xffff
        outgoing[channel] = number
        val datagram = ByteBuffer.allocate(8 + body.size).putShort((remoteId or 0x8000).toShort()).putShort(now().toShort())
            .put((command or 0x80).toByte()).put(channel.toByte()).putShort(number.toShort()).put(body).array()
        unacknowledged[channel shl 16 or number] = Sent(datagram, now())
        send(datagram)
    }

    @Synchronized private fun resend() {
        val time = now()
        for (sent in unacknowledged.values) if (time - sent.at > 150L shl minOf(sent.tries, 4)) {
            sent.at = time
            sent.tries++
            ByteBuffer.wrap(sent.datagram).putShort(2, time.toShort())
            send(sent.datagram)
        }
    }

    private fun send(datagram: ByteArray) { peer?.let { socket.send(DatagramPacket(datagram, datagram.size, it)) } }

    fun close() { open = false; socket.close() }
}

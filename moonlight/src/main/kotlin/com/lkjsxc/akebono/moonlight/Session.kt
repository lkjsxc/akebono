package com.lkjsxc.akebono.moonlight

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import javax.crypto.Cipher
import kotlin.concurrent.thread

/** One client's stream, from its launch request until it leaves. */
internal class Session(
    val client: PairedClient,
    private val address: InetAddress,
    private val key: ByteArray,
    private val keyId: Int,
    private val ports: Ports,
    private val picture: Picture,
    private val sound: Sound?,
    private val controls: Controls,
    private val onEnd: (Session) -> Unit,
) : Enet.Listener {
    /** Sent back by the client on each UDP port, so that a stranger cannot redirect the stream. */
    val pingWord = Crypto.hex(Crypto.random(8))
    val connectNumber = Crypto.random.nextInt() and Int.MAX_VALUE

    private val ended = AtomicBoolean()
    private val playing = AtomicBoolean()
    private val sockets = open(ports.at(ports.control), ports.at(ports.video), ports.at(ports.audio))
    private val control = sockets[0]
    private val video = sockets[1].apply { sendBufferSize = 2 shl 20 }
    private val audio = sockets[2]
    private val enet = Enet(control, address, connectNumber, this)
    private val frames = ArrayBlockingQueue<Pair<ByteArray, Boolean>>(4)
    private var settings = emptyMap<String, String>()
    @Volatile private var pictureStarted = false
    private var sent = 0
    /** Set when the client was removed: its input stops at once, before the stream does. */
    @Volatile var muted = false
    @Volatile var live = false
        private set

    init { thread(name = "ml-control", isDaemon = true) { enet.run() } }

    fun isFrom(other: InetAddress) = other == address

    fun play(announced: Map<String, String>) {
        if (!playing.compareAndSet(false, true)) return
        settings = announced
        worker("ml-video", ::sendVideo)
        if (sound != null) worker("ml-audio") { sendAudio(sound) }
    }

    private fun worker(name: String, run: () -> Unit) = thread(name = name, isDaemon = true) {
        try { run() } catch (e: Exception) { if (!ended.get()) { Log.info("$name: $e"); end() } }
    }

    private fun number(name: String, default: Int, range: IntRange) = (settings[name]?.toIntOrNull() ?: default).coerceIn(range)

    /** The client's address on this port, known once its ping arrives. */
    private fun awaitPing(socket: DatagramSocket): InetSocketAddress {
        val packet = DatagramPacket(ByteArray(64), 64)
        socket.soTimeout = 15_000
        while (true) {
            packet.length = 64
            socket.receive(packet)
            if (packet.address == address && packet.length >= 16 && String(packet.data, 0, 16, Charsets.US_ASCII) == pingWord) {
                return packet.socketAddress as InetSocketAddress
            }
        }
    }

    private fun sendVideo() {
        val to = awaitPing(video)
        val total = number("x-ml-video.configuredBitrateKbps", number("x-nv-vqos[0].bw.maximumBitrateKbps", 10_000, 500..150_000), 500..150_000)
        val request = PictureRequest(
            number("x-nv-video[0].clientViewportWd", 1280, 128..4096), number("x-nv-video[0].clientViewportHt", 720, 128..4096),
            number("x-nv-video[0].maxFPS", 60, 10..120), total * (100 - FEC_PERCENT) / 100 - 600.coerceAtMost(total / 4),
        )
        val packets = VideoPackets(
            number("x-nv-video[0].packetSize", 1024, 256..1392), FEC_PERCENT, number("x-nv-vqos[0].fec.minRequiredFecPackets", 2, 0..8),
        )
        Log.info("video: $request")
        picture.start(request) { frame, isKey ->
            // Never build up delay: when the network falls behind, start again from a key frame.
            if (!frames.offer(frame to isKey)) { frames.clear(); picture.requestKeyFrame() }
        }
        pictureStarted = true
        if (ended.get()) return picture.stop()
        var needKey = true
        while (!ended.get()) {
            val (frame, isKey) = frames.poll(200, TimeUnit.MILLISECONDS) ?: continue
            if (needKey && !isKey) { picture.requestKeyFrame(); continue }
            needKey = false
            val began = System.nanoTime()
            packets.split(frame, isKey).forEachIndexed { i, data ->
                // Large frames leave at no more than about 350 Mbit/s so that small router queues survive.
                if (i > 0 && i % 16 == 0) LockSupport.parkNanos(began + i / 16 * 500_000L - System.nanoTime())
                video.send(DatagramPacket(data, data.size, to))
            }
            live = true
        }
    }

    private fun sendAudio(sound: Sound) {
        val to = awaitPing(audio)
        val ms = number("x-nv-aqos.packetDuration", 5, 5..10).let { if (it < 10) 5 else 10 }
        val encrypted = number("x-nv-general.featureFlags", 0xa7, 0..Int.MAX_VALUE) and 0x20 != 0
        val packets = AudioPackets(key.takeIf { encrypted }, keyId, ms)
        // Parity needs packets of one size, hence constant bit rate.
        val opus = OpusEncoder(48_000, 2, OpusApplication.OPUS_APPLICATION_RESTRICTED_LOWDELAY).apply {
            bitrate = 128_000; useVBR = false; complexity = 5
        }
        val samples = ShortArray(48 * ms * 2)
        val out = ByteArray(1275)
        Log.info("audio: $ms ms packets, encrypted=$encrypted")
        sound.start()
        try {
            while (!ended.get() && sound.read(samples)) {
                val size = opus.encode(samples, 0, 48 * ms, out, 0, out.size)
                packets.wrap(out.copyOf(size)).forEach { audio.send(DatagramPacket(it, it.size, to)) }
            }
        } finally { sound.stop() }
    }

    override fun onConnected() = Log.info("control: connected")

    override fun onMessage(data: ByteArray) {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (b.remaining() < 28 || b.short.toInt() != 1) return
        val length = b.short.toInt() and 0xffff
        if (length < 24 || length > b.remaining()) return
        val sequence = b.int
        val tag = ByteArray(16).also(b::get)
        val text = ByteArray(length - 20).also(b::get)
        // This form of the protocol uses only the counter's low byte. See docs/moonlight.md.
        val iv = ByteArray(16).also { it[0] = sequence.toByte() }
        val plain = try { Crypto.gcm(Cipher.DECRYPT_MODE, key, iv, text + tag) } catch (_: java.security.GeneralSecurityException) {
            return Log.info("control: dropped a message that was not from this client")
        }
        val m = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        val type = m.short.toInt() and 0xffff
        val body = ByteArray(minOf(m.short.toInt() and 0xffff, m.remaining())).also(m::get)
        when (type) {
            0x0206 -> if (!muted && !ended.get()) InputReader.read(body)?.let(controls::onInput)
            0x0302, 0x0301 -> { Log.info("video: client asked for a key frame"); picture.requestKeyFrame() }
        }
    }

    override fun onGone() = end()

    fun end() {
        if (!ended.compareAndSet(false, true)) return
        if (enetOpen()) runCatching { enet.send(0, seal(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0109).putShort(4).order(ByteOrder.BIG_ENDIAN).putInt(0x80030023.toInt()).array())) }
        if (pictureStarted) picture.stop()
        controls.onInput(InputEvent.ReleaseAll)
        enet.close(); video.close(); audio.close()
        live = false
        onEnd(this)
    }

    private fun enetOpen() = !control.isClosed

    private fun seal(plain: ByteArray): ByteArray {
        val number = sent++
        val sealed = Crypto.gcm(Cipher.ENCRYPT_MODE, key, ByteArray(16).also { it[0] = number.toByte() }, plain)
        return ByteBuffer.allocate(8 + sealed.size).order(ByteOrder.LITTLE_ENDIAN).putShort(1).putShort((4 + sealed.size).toShort())
            .putInt(number).put(sealed, plain.size, 16).put(sealed, 0, plain.size).array()
    }

    companion object {
        const val FEC_PERCENT = 20

        /** All or none. Android frees a port only once the last thread has left its closed socket, so a quick return may have to wait. */
        private fun open(vararg at: InetSocketAddress): List<DatagramSocket> {
            val opened = ArrayList<DatagramSocket>()
            var tries = 0
            while (true) try {
                while (opened.size < at.size) opened += DatagramSocket(at[opened.size])
                return opened
            } catch (e: java.net.BindException) {
                if (++tries == 20) { opened.forEach { it.close() }; throw e }
                Thread.sleep(50)
            }
        }
    }
}

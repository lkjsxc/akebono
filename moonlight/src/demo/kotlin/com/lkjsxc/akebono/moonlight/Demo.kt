package com.lkjsxc.akebono.moonlight

import java.io.File
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Usage: demo PORT DIRECTORY [ADDRESS TO LISTEN ON]. The PIN is read from DIRECTORY/pin once it appears there. */
fun main(args: Array<String>) {
    val dir = File(args[1]).apply { mkdirs() }
    val began = System.nanoTime()
    fun say(line: String) = println("%.3f %s".format((System.nanoTime() - began) / 1e9, line))
    Log.info = ::say
    val picture = TestPicture()
    val controls = object : Controls {
        override fun onInput(event: InputEvent) {
            say("input $event")
            if (event is InputEvent.MouseButton && event.down || event is InputEvent.Key && event.down ||
                event is InputEvent.Touch && event.phase == InputEvent.Phase.DOWN) picture.flip()
        }
    }
    val owner = object : Owner {
        override fun askPin(address: String): String? {
            say("asking for the PIN")
            val file = File(dir, "pin")
            repeat(300) { if (file.exists() && file.length() >= 4) return file.readText().trim().also { file.delete() }; Thread.sleep(100) }
            return null
        }
        override fun onPaired(client: PairedClient) = say("paired")
        override fun onStreaming(client: PairedClient?) = say(if (client == null) "stream ended" else "stream began")
    }
    MoonlightHost("akebono test", FileStore(dir), owner, picture, Tone(), controls, Ports(args[0].toInt(), args.getOrNull(2)?.let(java.net.InetAddress::getByName)))
    say("ready")
    Thread.sleep(Long.MAX_VALUE)
}

class FileStore(private val dir: File) : Store {
    override fun loadIdentity() = File(dir, "key").takeIf { it.exists() }?.let { it.readBytes() to File(dir, "certificate").readBytes() }
    override fun saveIdentity(key: ByteArray, certificate: ByteArray) {
        File(dir, "key").apply { createNewFile(); setReadable(false, false); setReadable(true, true); writeBytes(key) }
        File(dir, "certificate").writeBytes(certificate)
    }
    override fun clients() = File(dir, "clients").listFiles().orEmpty().map { PairedClient(it.readBytes(), it.lastModified()) }
    override fun saveClients(clients: List<PairedClient>) {
        val folder = File(dir, "clients").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        clients.forEach { File(folder, "%08x".format(it.certificate.contentHashCode())).writeBytes(it.certificate) }
    }
    override fun hostId() = File(dir, "id").apply { if (!exists()) writeText(java.util.UUID.randomUUID().toString()) }.readText()
}

/**
 * A sweeping bar on grey. Top left, 32 blocks of 16 pixels spell the frame's
 * wall-clock milliseconds, first block highest. Below them, a patch turns black
 * or white at every press.
 */
class TestPicture : Picture {
    @Volatile private var white = false
    @Volatile private var run: Process? = null
    fun flip() { white = !white }
    override fun requestKeyFrame() {} // one arrives every second

    override fun start(request: PictureRequest, send: (ByteArray, Boolean) -> Unit) {
        val (w, h, fps, kbps) = request
        val ffmpeg = ProcessBuilder(
            "ffmpeg", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "${w}x$h", "-r", "$fps", "-i", "-",
            "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-profile:v", "high", "-g", "$fps", "-b:v", "${kbps}k",
            "-maxrate", "${kbps}k", "-bufsize", "${kbps / 10}k", "-threads", "2", "-x264-params", "aud=1", "-flush_packets", "1", "-f", "h264", "-",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        run = ffmpeg
        thread(name = "draw", isDaemon = true) {
            runCatching {
                val out = ffmpeg.outputStream
                val frame = ByteArray(w * h * 3 / 2)
                val began = System.nanoTime()
                var n = 0L
                while (ffmpeg.isAlive) {
                    LockSupport.parkNanos(began + n * 1_000_000_000 / fps - System.nanoTime())
                    if (System.nanoTime() < began + n * 1_000_000_000 / fps) continue
                    draw(frame, w, h, (n * 8 % w).toInt())
                    out.write(frame); out.flush()
                    n++
                }
            }
        }
        thread(name = "encoded", isDaemon = true) {
            // An access unit ends where the next delimiter (00 00 00 01 09) begins, so
            // this adds one frame of delay that a real encoder does not have.
            val input = ffmpeg.inputStream
            var held = ByteArray(0)
            val chunk = ByteArray(1 shl 16)
            while (true) {
                val size = runCatching { input.read(chunk) }.getOrDefault(-1)
                if (size < 0) break
                var from = maxOf(4, held.size - 4)
                held += chunk.copyOf(size)
                while (true) {
                    val at = (from until held.size - 4).firstOrNull {
                        held[it] == 0.toByte() && held[it + 1] == 0.toByte() && held[it + 2] == 0.toByte() && held[it + 3] == 1.toByte() && held[it + 4] == 9.toByte()
                    } ?: break
                    val unit = held.copyOf(at)
                    held = held.copyOfRange(at, held.size)
                    from = 4
                    send(unit, isKey(unit))
                }
            }
        }
    }

    private fun isKey(unit: ByteArray): Boolean {
        for (i in 0 until minOf(unit.size - 3, 256)) {
            if (unit[i] == 0.toByte() && unit[i + 1] == 0.toByte() && unit[i + 2] == 1.toByte() && unit[i + 3].toInt() and 31 == 7) return true
        }
        return false
    }

    private fun draw(frame: ByteArray, w: Int, h: Int, bar: Int) {
        frame.fill(110, 0, w * h)
        frame.fill(128.toByte(), w * h)
        fun box(x: Int, y: Int, bw: Int, bh: Int, value: Int) {
            for (row in y until minOf(h, y + bh)) frame.fill(value.toByte(), row * w + x, row * w + minOf(w, x + bw))
        }
        box(bar, 100, 40, h - 100, 220)
        for (y in h / 2 / 2 until h / 2 / 2 + 60) frame.fill(200.toByte(), w * h + y * (w / 2), w * h + y * (w / 2) + w / 2)
        val time = System.currentTimeMillis().toInt()
        for (bit in 0 until 32) box(bit * 16, 0, 16, 32, if (time ushr (31 - bit) and 1 == 1) 235 else 16)
        box(0, 32, 128, 64, if (white) 235 else 16)
    }

    override fun stop() { run?.destroy(); run = null }
}

/** A 440 Hz tone on the left and 660 Hz on the right. */
class Tone : Sound {
    private var began = 0L
    private var at = 0L
    override fun start() { began = System.nanoTime(); at = 0 }
    override fun read(into: ShortArray): Boolean {
        for (i in 0 until into.size / 2) {
            into[i * 2] = (sin(2 * PI * 440 * at / 48_000) * 6000).toInt().toShort()
            into[i * 2 + 1] = (sin(2 * PI * 660 * at / 48_000) * 6000).toInt().toShort()
            at++
        }
        LockSupport.parkNanos(began + at * 1_000_000_000 / 48_000 - System.nanoTime())
        return true
    }
    override fun stop() {}
}

package com.lkjsxc.akebono.moonlight

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MemoryStore : Store {
    private var identity: Pair<ByteArray, ByteArray>? = null
    private var known = emptyList<PairedClient>()
    override fun loadIdentity() = identity
    override fun saveIdentity(key: ByteArray, certificate: ByteArray) { identity = key to certificate }
    override fun clients() = known
    override fun saveClients(clients: List<PairedClient>) { known = clients }
    override fun hostId() = "test"
}

class ProtocolTest {
    private val still = object : Picture {
        override fun start(request: PictureRequest, send: (ByteArray, Boolean) -> Unit) {}
        override fun requestKeyFrame() {}
        override fun stop() {}
    }

    /** Plays the client's side of pairing; returns whether both sides were satisfied. */
    private fun pair(port: Int, client: Identity, pin: String): Boolean {
        fun ask(query: String): String = URL("http://127.0.0.1:$port/pair?uniqueid=1&$query").readText()
        fun String.element(name: String) = Crypto.unhex(substringAfter("<$name>").substringBefore("</$name>"))
        val salt = Crypto.random(16)
        val key = Crypto.sha256(salt, pin.toByteArray()).copyOf(16)
        val first = ask("phrase=getservercert&salt=${Crypto.hex(salt)}&clientcert=${Crypto.hex(Crypto.pem(client.certificate).toByteArray())}")
        if ("<paired>1" !in first) return false
        val pem = String(first.element("plaincert"))
        val host = Crypto.certificate(java.util.Base64.getMimeDecoder().decode(pem.lines().filterNot { it.startsWith("--") }.joinToString("")))
        val challenge = Crypto.random(16)
        val answer = Crypto.ecb(Cipher.DECRYPT_MODE, key, ask("clientchallenge=${Crypto.hex(Crypto.ecb(Cipher.ENCRYPT_MODE, key, challenge))}").element("challengeresponse"))
        val secret = Crypto.random(16)
        val hash = Crypto.sha256(answer.copyOfRange(32, 48), client.certificate.signature, secret)
        val proof = ask("serverchallengeresp=${Crypto.hex(Crypto.ecb(Cipher.ENCRYPT_MODE, key, hash))}").element("pairingsecret")
        val hostOk = Crypto.sha256(challenge, host.signature, proof.copyOf(16)).contentEquals(answer.copyOf(32))
        val end = ask("clientpairingsecret=${Crypto.hex(secret + client.sign(secret))}")
        return hostOk && "<paired>1" in end
    }

    private fun secure(port: Int, client: Identity?): String {
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            if (client != null) setKeyEntry("c", client.key, CharArray(0), arrayOf(client.certificate))
        }
        val any = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, t: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, t: String) {}
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val managers = KeyManagerFactory.getInstance("PKIX").apply { init(keys, CharArray(0)) }.keyManagers
        val context = SSLContext.getInstance("TLS").apply { init(managers, arrayOf(any), null) }
        return (URL("https://127.0.0.1:$port/applist").openConnection() as HttpsURLConnection).run {
            sslSocketFactory = context.socketFactory
            setHostnameVerifier { _, _ -> true }
            inputStream.readBytes().decodeToString()
        }
    }

    /** The client knows only the 16-bit number in the packet, which starts again after 5.5 minutes of sound. */
    @Test fun soundStaysReadableWhenItsNumberStartsAgain() {
        val key = ByteArray(16) { it.toByte() }
        val keyId = 0x7ffffff0
        val sound = ByteArray(40) { (it * 3).toByte() }
        val packets = AudioPackets(key, keyId, 5)
        repeat(65_540) {
            val packet = ByteBuffer.wrap(packets.wrap(sound).first())
            if (it !in 65_530..65_539) return@repeat
            val iv = ByteBuffer.allocate(16).putInt(keyId + (packet.getShort(2).toInt() and 0xffff)).array()
            val opened = Cipher.getInstance("AES/CBC/PKCS5Padding")
                .apply { init(Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv)) }
                .doFinal(packet.array(), 12, packet.capacity() - 12)
            assertContentEquals(sound, opened, "packet $it")
        }
    }

    @Test fun onlyTheRightPinPairs() {
        val store = MemoryStore()
        val owner = object : Owner { override fun askPin(address: String) = "4821" }
        val client = Identity.of(MemoryStore())
        val stranger = Identity.of(MemoryStore())
        MoonlightHost("t", store, owner, still, null, { }, Ports(41989)).use {
            assertFalse(pair(41989, client, "4822"))
            assertTrue(store.clients().isEmpty())
            assertTrue("status_code=\"401\"" in secure(41984, client))
            assertTrue(pair(41989, client, "4821"))
            assertTrue("<AppTitle>" in secure(41984, client))
            assertTrue("status_code=\"401\"" in secure(41984, stranger))
            assertTrue("status_code=\"401\"" in secure(41984, null))
            it.forget(store.clients().single())
            assertTrue("status_code=\"401\"" in secure(41984, client))
        }
    }

    /** Otherwise a stranger who asks first gets the PIN that the other device shows. */
    @Test fun twoDevicesAskingAtOncePairNeither() {
        val typed = java.util.concurrent.CountDownLatch(1)
        val asked = java.util.concurrent.CountDownLatch(1)
        val owner = object : Owner { override fun askPin(address: String): String { asked.countDown(); typed.await(); return "4821" } }
        val client = Identity.of(MemoryStore())
        val pairing = Pairing(Identity.of(MemoryStore()), owner) { }
        val query = mapOf("uniqueid" to "1", "phrase" to "getservercert", "salt" to Crypto.hex(Crypto.random(16)),
            "clientcert" to Crypto.hex(Crypto.pem(client.certificate).toByteArray()))
        var first: Map<String, String>? = emptyMap()
        val waiting = thread { first = pairing.handle(query, "10.0.0.1") }
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        assertNull(pairing.handle(query, "10.0.0.2"))
        typed.countDown()
        waiting.join()
        assertNull(first)
        assertTrue("plaincert" in pairing.handle(query, "10.0.0.1")!!)
    }

    @Test fun parityRepairsLostShards() {
        val data = List(5) { Crypto.random(100) }
        val fec = Fec(5, 2)
        val parity = fec.parity(data, 100)
        // Lose shards 1 and 3; solve the two equations for them.
        fun factor(row: Int, column: Int) = Fec.inverse((2 + column) xor row)
        val rest = data.mapIndexed { i, d -> if (i == 1 || i == 3) ByteArray(100) else d }
        val partial = fec.parity(rest, 100)
        for (k in 0 until 100) {
            val r = IntArray(2) { (parity[it][k].toInt() xor partial[it][k].toInt()) and 255 }
            val (a, b, c, d) = listOf(factor(0, 1), factor(0, 3), factor(1, 1), factor(1, 3))
            val det = Fec.inverse(Fec.multiply(a, d) xor Fec.multiply(b, c))
            assertEquals(data[1][k].toInt() and 255, Fec.multiply(det, Fec.multiply(d, r[0]) xor Fec.multiply(b, r[1])))
            assertEquals(data[3][k].toInt() and 255, Fec.multiply(det, Fec.multiply(c, r[0]) xor Fec.multiply(a, r[1])))
        }
    }

    @Test fun framesSurviveSplitting() {
        for (size in listOf(1, 1000, 1008, 1009, 90_000, 91_000, 400_000)) {
            val frame = Crypto.random(size)
            val packets = VideoPackets(1024, 20, 2).split(frame, true)
            var expected = 0
            val body = java.io.ByteArrayOutputStream()
            for (p in packets) {
                assertEquals(1040, p.size)
                assertEquals(expected++ and 0xffff, ByteBuffer.wrap(p).getShort(2).toInt() and 0xffff)
                val info = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getInt(28)
                if ((info ushr 12 and 0x3ff) < (info ushr 22)) body.write(p, 32, 1008)
            }
            val all = body.toByteArray()
            assertContentEquals(frame, all.copyOfRange(8, 8 + size))
            val last = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt()
            assertEquals(size + 8, all.size - 1008 + last)
        }
    }

    /** The client works out how many parity packets a block has from its percentage, and repairs with that number. */
    @Test fun theClientCountsTheParityThatWasSent() {
        for (minimum in 0..2) {
            val packets = VideoPackets(1024, 20, minimum)
            for (count in 1..700) {
                val blocks = packets.split(ByteArray(count * 1008 - 8), false).groupBy { it[27] }
                for (block in blocks.values) {
                    val info = ByteBuffer.wrap(block.first()).order(ByteOrder.LITTLE_ENDIAN).getInt(28)
                    val data = info ushr 22
                    val percent = info ushr 4 and 0xff
                    assertEquals(block.size - data, (data * percent + 99) / 100, "$data data packets, at least $minimum parity")
                }
            }
        }
    }

    /** The client would build the frames after a gap on the wrong picture. */
    @Test fun nothingFollowsDroppedFramesUntilAKeyFrame() {
        var asked = 0
        val frames = Frames { asked++ }
        fun put(name: Int, key: Boolean, now: Long) = frames.put(byteArrayOf(name.toByte()), key, now)
        fun taken() = generateSequence { frames.take(0)?.first?.single()?.toInt() }.toList()
        put(1, true, 0)
        for (n in 2..4) put(n, false, 0)
        put(5, false, 10) // no room: 1 to 5 are gone
        put(6, false, 20)
        assertEquals(emptyList(), taken())
        assertEquals(1, asked)
        put(7, false, 600)
        assertEquals(2, asked)
        put(8, true, 610)
        put(9, false, 620)
        assertEquals(listOf(8, 9), taken())
        assertEquals(2, asked)
    }

    @Test fun readsInput() {
        fun read(hex: String) = InputReader.read(Crypto.unhex(hex.replace(" ", "")))
        assertEquals(InputEvent.MouseBy(-1, 0), read("00000008 07000000 ffff 0000"))
        assertEquals(InputEvent.MouseTo(0x5b8 / 1919f, 0x210 / 1079f), read("0000000e 05000000 05b8 0210 0000 077f 0437"))
        assertEquals(InputEvent.MouseButton(1, true), read("00000005 08000000 01"))
        assertEquals(InputEvent.Key(0xa4, true, 4), read("0000000a 03000000 00 a480 04 0000"))
        assertEquals(InputEvent.Scroll(-120, 0), read("0000000a 0a000000 ff88 ff88 0000"))
        assertEquals(InputEvent.Touch(InputEvent.Phase.DOWN, 7, .5f, .25f, 1f),
            read("00000020 02000055 01 00 0000 07000000 0000003f 0000803e 0000803f 00000000 00000000"))
        assertNull(read("000000ff 07000000 ffff"))
    }

    @Test fun controlChannelKeepsOrderAndRefusesStrangers() {
        val server = DatagramSocket(0)
        val got = LinkedBlockingQueue<String>()
        val local = InetAddress.getLoopbackAddress()
        val enet = Enet(server, local, 77, object : Enet.Listener {
            override fun onConnected() { got += "connected" }
            override fun onMessage(data: ByteArray) { got += String(data) }
            override fun onGone() { got += "gone" }
        })
        thread(isDaemon = true) { enet.run() }
        val client = DatagramSocket().apply { soTimeout = 1000 }
        fun send(id: Int, command: Int, channel: Int, number: Int, body: ByteArray) {
            val d = ByteBuffer.allocate(8 + body.size).putShort((id or 0x8000).toShort()).putShort(5)
                .put((command or 0x80).toByte()).put(channel.toByte()).putShort(number.toShort()).put(body).array()
            client.send(DatagramPacket(d, d.size, local, server.localPort))
        }
        fun connect(data: Int) = send(0xfff, 2, 0xff, 1, ByteBuffer.allocate(44).putShort(9).putShort(-1)
            .putInt(1400).putInt(65536).putInt(3).putInt(0).putInt(0).putInt(5000).putInt(2).putInt(2).putInt(1234).putInt(data).array())
        fun message(text: String) = ByteBuffer.allocate(2 + text.length).putShort(text.length.toShort()).put(text.toByteArray()).array()
        connect(76)
        assertNull(got.poll(300, TimeUnit.MILLISECONDS))
        connect(77)
        assertEquals("connected", got.poll(1, TimeUnit.SECONDS))
        send(0, 6, 0, 2, message("two"))
        send(0, 6, 0, 1, message("one"))
        send(0, 6, 0, 1, message("one"))
        send(0, 6, 0, 3, message("three"))
        assertEquals(listOf("one", "two", "three"), List(3) { got.poll(1, TimeUnit.SECONDS) })
        // Unreliable messages carry the last reliable number and one of their own. The network may delay or repeat them.
        fun move(after: Int, number: Int, text: String) =
            send(0, 7, 0, after, ByteBuffer.allocate(4 + text.length).putShort(number.toShort()).put(message(text)).array())
        move(3, 1, "first")
        move(3, 3, "third")
        move(3, 2, "second")
        move(3, 3, "third")
        send(0, 6, 0, 4, message("up"))
        move(3, 4, "fourth")
        move(4, 1, "next")
        send(0, 6, 0, 5, message("end"))
        assertEquals(listOf("first", "third", "up", "next", "end"), generateSequence { got.poll(1, TimeUnit.SECONDS) }.take(5).toList())
        send(0, 4, 0xff, 2, ByteArray(4))
        assertEquals("gone", got.poll(1, TimeUnit.SECONDS))
    }
}

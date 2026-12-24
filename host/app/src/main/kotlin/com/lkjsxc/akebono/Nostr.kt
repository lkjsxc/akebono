package com.lkjsxc.akebono

import java.math.BigInteger
import java.security.SecureRandom

/** The one kind of event sent through Nostr relays, signed as they ask (NIP-01, BIP-340). */
object Nostr {
    /** Of the "ephemeral" kinds, which relays pass on and need not store. */
    const val KIND = 26712

    /**
     * The key lives as long as this object and protects nothing: what the two ends believe is signed and sealed elsewhere.
     * So this need not hide its timing.
     */
    class Signer(secret: ByteArray = random(32)) {
        private val d: BigInteger
        private val key: ByteArray
        init {
            val d0 = number(secret).mod(N)
            val (x, y) = times(d0)
            d = if (y.testBit(0)) N - d0 else d0
            key = bytes(x)
        }

        fun event(topic: String, content: String, at: Long): String {
            // Topic and content are hex and base64url, so nothing in them needs escaping.
            val tags = """[["x","$topic"]]"""
            val id = Protocol.sha256("""[0,"${hex(key)}",$at,$KIND,$tags,"$content"]""".toByteArray())
            return """["EVENT",{"id":"${hex(id)}","pubkey":"${hex(key)}","created_at":$at,"kind":$KIND,"tags":$tags,"content":"$content","sig":"${hex(sign(id))}"}]"""
        }

        fun sign(message: ByteArray, aux: ByteArray = random(32)): ByteArray {
            val mask = tagged("BIP0340/aux", aux)
            val t = ByteArray(32).also { t -> bytes(d).forEachIndexed { i, b -> t[i] = (b.toInt() xor mask[i].toInt()).toByte() } }
            val k0 = number(tagged("BIP0340/nonce", t, key, message)).mod(N)
            val (x, y) = times(k0)
            val k = if (y.testBit(0)) N - k0 else k0
            val e = number(tagged("BIP0340/challenge", bytes(x), key, message)).mod(N)
            return bytes(x) + bytes((k + e * d).mod(N))
        }
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private val P = BigInteger("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f", 16)
    private val N = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
    private val GX = BigInteger("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798", 16)
    private val GY = BigInteger("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8", 16)

    private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }
    private fun number(bytes: ByteArray) = BigInteger(1, bytes)
    private fun bytes(n: BigInteger) = n.toByteArray().let { ByteArray(maxOf(0, 32 - it.size)) + it.takeLast(32) }
    private fun tagged(tag: String, vararg parts: ByteArray) =
        Protocol.sha256(parts.fold(Protocol.sha256(tag.toByteArray()).let { it + it }) { all, part -> all + part })

    /** k times the curve's base point, in Jacobian coordinates until the end. */
    private fun times(k: BigInteger): Pair<BigInteger, BigInteger> {
        var x = BigInteger.ZERO
        var y = BigInteger.ONE
        var z = BigInteger.ZERO // Nothing yet.
        for (i in 255 downTo 0) {
            val a = x * x % P
            val b = y * y % P
            val d = x.shiftLeft(2) * b % P
            val e = a.multiply(BigInteger.valueOf(3)) % P
            val x2 = (e * e - d.shiftLeft(1)).mod(P)
            z = y.shiftLeft(1) * z % P
            y = (e * (d - x2) - (b * b).shiftLeft(3)).mod(P)
            x = x2
            if (!k.testBit(i)) continue
            if (z.signum() == 0) { x = GX; y = GY; z = BigInteger.ONE; continue }
            val zz = z * z % P
            val h = (GX * zz - x).mod(P)
            val r = (GY * zz % P * z - y).mod(P)
            val hh = h * h % P
            val v = x * hh % P
            val hhh = h * hh % P
            x = (r * r - hhh - v.shiftLeft(1)).mod(P)
            y = (r * (v - x) - y * hhh).mod(P)
            z = z * h % P
        }
        val w = z.modInverse(P)
        val ww = w * w % P
        return x * ww % P to y * ww % P * w % P
    }
}

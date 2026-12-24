package com.lkjsxc.akebono

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The strings both ends sign. Each has its own label, so one can never stand in for another. */
object Protocol {
    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun challenge(viewerNonce: String, hostNonce: String, viewerKey: String) =
        "akebono-challenge-v1\n$viewerNonce\n$hostNonce\n$viewerKey"
    fun offer(hostNonce: String, viewerNonce: String, hostId: String, sdp: String) =
        "akebono-offer-v1\n$hostNonce\n$viewerNonce\n$hostId\n${b64(sha256(sdp.toByteArray()))}"
    fun servers(viewerNonce: String, hostNonce: String, viewerKey: String, ice: String) =
        "akebono-servers-v1\n$viewerNonce\n$hostNonce\n$viewerKey\n${b64(sha256(ice.toByteArray()))}"
    fun answer(viewerNonce: String, hostNonce: String, viewerKey: String, sdp: String) =
        "akebono-answer-v1\n$viewerNonce\n$hostNonce\n$viewerKey\n${b64(sha256(sdp.toByteArray()))}"

    fun pairProof(secret: ByteArray, hostNonce: String, viewerKey: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal("akebono-pair-v1\n$hostNonce\n$viewerKey".toByteArray())
        }

    fun hostId(spki: ByteArray): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
        val bits = sha256(spki)
        return buildString {
            var buffer = 0
            var count = 0
            for (byte in bits) {
                buffer = (buffer shl 8) or (byte.toInt() and 255)
                count += 8
                while (count >= 5 && length < 26) {
                    count -= 5
                    append(alphabet[(buffer shr count) and 31])
                }
                buffer = buffer and ((1 shl count) - 1)
            }
        }
    }

    /** WebCrypto writes r||s where Java wants DER. */
    fun rawToDer(raw: ByteArray): ByteArray {
        require(raw.size == 64)
        fun integer(part: ByteArray): ByteArray {
            var value = part.dropWhile { it == 0.toByte() }.toByteArray()
            if (value.isEmpty() || value[0] < 0) value = byteArrayOf(0) + value
            return byteArrayOf(2, value.size.toByte()) + value
        }
        val body = integer(raw.copyOfRange(0, 32)) + integer(raw.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    fun derToRaw(der: ByteArray): ByteArray {
        val out = ByteArray(64)
        var at = 2
        for (end in intArrayOf(32, 64)) {
            val size = der[at + 1].toInt()
            val value = der.copyOfRange(at + 2, at + 2 + size).dropWhile { it == 0.toByte() }.toByteArray()
            value.copyInto(out, end - value.size)
            at += 2 + size
        }
        return out
    }
}

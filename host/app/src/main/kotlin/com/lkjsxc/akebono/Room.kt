package com.lkjsxc.akebono

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Where this device and one viewer, or whoever holds the pairing link, leave each other messages. The secret gives the topics their
 * names and seals what is said there, so a relay learns neither who meets nor what they say. It opens no session: keys do that.
 */
class Room(val secret: ByteArray) {
    companion object {
        private fun hmac(key: ByteArray, text: String): ByteArray =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(text.toByteArray()) }

        /** The link's own room, or with a viewer's key the one that viewer keeps after pairing. */
        fun of(link: ByteArray, viewerKey: String = "") = Room(hmac(link, "akebono-room-v1\n$viewerKey"))
        private const val MOST = 64 shl 10
    }

    class Said(val peer: String, val bodies: List<JSONObject>)

    /** Where this device listens. */
    val topic = topicOf("host")
    private val key = SecretKeySpec(hmac(secret, "akebono-seal-v1"), "AES")
    fun topicOf(peer: String) = Nostr.hex(hmac(secret, "akebono-topic-v1\n$peer"))

    private fun cipher(mode: Int, iv: ByteArray, topic: String) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, iv))
        updateAAD(topic.toByteArray())
    }

    fun seal(topic: String, peer: String, bodies: List<JSONObject>): String {
        val plain = JSONObject().put("p", peer).put("b", JSONArray(bodies)).toString().toByteArray()
        val small = Deflater().run {
            setInput(plain); finish()
            val out = ByteArrayOutputStream()
            val part = ByteArray(4096)
            while (!finished()) out.write(part, 0, deflate(part))
            end()
            out.toByteArray()
        }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return Protocol.b64(iv + cipher(Cipher.ENCRYPT_MODE, iv, topic).doFinal(small))
    }

    /** Null for anything the other end did not say. */
    fun unseal(topic: String, content: String): Said? = runCatching {
        val bytes = Protocol.unb64(content)
        val small = cipher(Cipher.DECRYPT_MODE, bytes.copyOf(12), topic).doFinal(bytes, 12, bytes.size - 12)
        val plain = ByteArray(MOST)
        val size = Inflater().run { setInput(small); inflate(plain).also { check(finished()); end() } }
        val said = JSONObject(String(plain, 0, size))
        val bodies = said.getJSONArray("b")
        Said(said.getString("p").also { require(it.length in 8..32) }, (0 until bodies.length()).map(bodies::getJSONObject))
    }.getOrNull()
}

package com.lkjsxc.akebono.moonlight

import java.security.MessageDigest
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.Cipher

/**
 * Both sides prove that they know the PIN and own their certificate. One attempt
 * runs at a time, each step is accepted once and in order, and any error ends it.
 */
internal class Pairing(private val identity: Identity, private val owner: Owner, private val trust: (X509Certificate) -> Unit) {
    private class Attempt(val client: String, val certificate: X509Certificate, val key: ByteArray) {
        val secret = Crypto.random(16)
        val challenge = Crypto.random(16)
        var clientHash: ByteArray? = null
        var step = 1
        val began = System.nanoTime()
    }

    private var attempt: Attempt? = null
    /** Whose PIN the person is being asked for; two addresses at once end the attempt. */
    private var asking: String? = null
    private var contested = false

    /** Returns the reply's elements; null refuses. */
    fun handle(query: Map<String, String>, address: String): Map<String, String>? {
        val client = "${query["uniqueid"]}@$address"
        return try {
            if (query["phrase"] == "getservercert") return begin(client, query, address)
            synchronized(this) { next(client, query) } ?: throw SecurityException("refused")
        } catch (e: Exception) {
            Log.info("pairing with $address failed: ${e.message}")
            synchronized(this) { if (attempt?.client == client) attempt = null }
            null
        }
    }

    private fun begin(client: String, query: Map<String, String>, address: String): Map<String, String>? {
        val salt = Crypto.unhex(query.getValue("salt")).also { require(it.size == 16) { "salt" } }
        val pem = String(Crypto.unhex(query.getValue("clientcert")), Charsets.US_ASCII)
        val base64 = pem.substringAfter("-----BEGIN CERTIFICATE-----").substringBefore("-----END CERTIFICATE-----")
        val certificate = Crypto.certificate(Base64.getMimeDecoder().decode(base64))
        synchronized(this) {
            asking?.let { if (it != address) contested = true; return null }
            asking = address
            contested = false
            attempt = null
        }
        val pin = try { owner.askPin(address) } finally { synchronized(this) { asking = null } }
        // A stranger who asked first would otherwise get the PIN meant for the other device, and could work it out.
        if (synchronized(this) { contested }) throw SecurityException("two devices asked at once")
        if (pin == null || !pin.matches(Regex("\\d{4}"))) throw SecurityException("no PIN was entered")
        synchronized(this) { attempt = Attempt(client, certificate, Crypto.sha256(salt, pin.toByteArray()).copyOf(16)) }
        return mapOf("plaincert" to Crypto.hex(Crypto.pem(identity.certificate).toByteArray()))
    }

    private fun next(client: String, query: Map<String, String>): Map<String, String>? {
        val a = attempt?.takeIf { it.client == client } ?: return null
        if (System.nanoTime() - a.began > 60_000_000_000) return null
        query["clientchallenge"]?.let {
            if (a.step++ != 1) return null
            val asked = Crypto.ecb(Cipher.DECRYPT_MODE, a.key, Crypto.unhex(it))
            val hash = Crypto.sha256(asked, identity.certificate.signature, a.secret)
            return mapOf("challengeresponse" to Crypto.hex(Crypto.ecb(Cipher.ENCRYPT_MODE, a.key, hash + a.challenge)))
        }
        query["serverchallengeresp"]?.let {
            if (a.step++ != 2) return null
            a.clientHash = Crypto.ecb(Cipher.DECRYPT_MODE, a.key, Crypto.unhex(it))
            return mapOf("pairingsecret" to Crypto.hex(a.secret + identity.sign(a.secret)))
        }
        query["clientpairingsecret"]?.let {
            if (a.step++ != 3) return null
            attempt = null
            val sent = Crypto.unhex(it)
            require(sent.size > 16) { "secret" }
            val secret = sent.copyOf(16)
            val expected = Crypto.sha256(a.challenge, a.certificate.signature, secret)
            if (!MessageDigest.isEqual(expected, a.clientHash)) throw SecurityException("wrong PIN")
            val signed = Signature.getInstance("SHA256withRSA").run {
                initVerify(a.certificate.publicKey); update(secret); verify(sent, 16, sent.size - 16)
            }
            if (!signed) throw SecurityException("the client does not own its certificate")
            trust(a.certificate)
            return emptyMap()
        }
        return null
    }
}

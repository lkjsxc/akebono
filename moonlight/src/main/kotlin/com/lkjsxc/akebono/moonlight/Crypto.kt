package com.lkjsxc.akebono.moonlight

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object Crypto {
    val random = SecureRandom()
    fun random(size: Int) = ByteArray(size).also(random::nextBytes)

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    fun unhex(text: String): ByteArray {
        require(text.length % 2 == 0) { "odd hex" }
        return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    fun ecb(mode: Int, key: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/NoPadding").apply { init(mode, SecretKeySpec(key, "AES")) }.doFinal(data)

    fun cbc(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding")
            .apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)

    /** The wire puts the tag before the text; Java wants it after. */
    fun gcm(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }.doFinal(data)

    fun certificate(der: ByteArray) =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    fun pem(certificate: X509Certificate) = "-----BEGIN CERTIFICATE-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded) + "\n-----END CERTIFICATE-----\n"
}

/** The host's long-lived RSA key and self-signed certificate. */
internal class Identity private constructor(val key: PrivateKey, val certificate: X509Certificate) {
    fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withRSA").apply { initSign(key); update(data) }.sign()

    companion object {
        fun of(store: Store): Identity {
            store.loadIdentity()?.let { (key, certificate) ->
                return Identity(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), Crypto.certificate(certificate))
            }
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val der = selfSigned(pair.public.encoded, pair.private)
            store.saveIdentity(pair.private.encoded, der)
            return Identity(pair.private, Crypto.certificate(der))
        }

        // RFC 5280 in the few lines this needs; neither the JDK nor Android offers a public builder.
        private fun selfSigned(publicKey: ByteArray, key: PrivateKey): ByteArray {
            val sha256Rsa = tlv(0x30, tlv(0x06, Crypto.unhex("2a864886f70d01010b")), tlv(0x05))
            val name = tlv(0x30, tlv(0x31, tlv(0x30, tlv(0x06, Crypto.unhex("550403")), tlv(0x0c, "akebono".toByteArray()))))
            val body = tlv(
                0x30,
                tlv(0xa0, tlv(0x02, byteArrayOf(2))),
                tlv(0x02, BigInteger(120, Crypto.random).setBit(119).toByteArray()),
                sha256Rsa, name,
                tlv(0x30, tlv(0x17, "250101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray())),
                name, publicKey,
            )
            val signature = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(body) }.sign()
            return tlv(0x30, body, sha256Rsa, tlv(0x03, byteArrayOf(0), signature))
        }

        private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            val out = ByteArrayOutputStream()
            out.write(tag)
            if (size < 128) out.write(size) else {
                val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
                out.write(0x80 or length.size)
                out.write(length)
            }
            parts.forEach(out::write)
            return out.toByteArray()
        }
    }
}

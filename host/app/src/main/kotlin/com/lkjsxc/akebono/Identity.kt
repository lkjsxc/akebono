package com.lkjsxc.akebono

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec

/** This device's key. It is created in the Android Keystore and cannot leave it. */
object Identity {
    private const val ALIAS = "akebono-host"
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    val spki: ByteArray by lazy {
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256).build(),
                )
                generateKeyPair()
            }
        }
        store.getCertificate(ALIAS).publicKey.encoded
    }
    val id: String by lazy { Protocol.hostId(spki) }

    fun sign(text: String): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(store.getKey(ALIAS, null) as PrivateKey)
        update(text.toByteArray())
        sign()
    }

    fun verify(viewerKey: String, text: String, rawSignature: String): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Protocol.unb64(viewerKey)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(text.toByteArray())
            verify(Protocol.rawToDer(Protocol.unb64(rawSignature)))
        }
    }.getOrDefault(false)
}

/** [room] is where it finds this device again: the secret of a [Room]. */
data class Viewer(val key: String, val name: String, val lastSeen: Long, val room: String)

/** Paired viewers. Removing one here is what revokes it. */
class Viewers(context: Context) {
    private val prefs = context.getSharedPreferences("viewers", Context.MODE_PRIVATE)

    @Synchronized fun all(): List<Viewer> {
        val list = JSONArray(prefs.getString("list", "[]"))
        return (0 until list.length()).map { list.getJSONObject(it) }
            // One paired by a version that used a server has no room, and must be paired again.
            .filter { it.has("room") }.map { Viewer(it.getString("key"), it.getString("name"), it.getLong("seen"), it.getString("room")) }
    }

    fun find(key: String) = all().find { it.key == key }

    @Synchronized fun put(viewer: Viewer) = save(all().filter { it.key != viewer.key } + viewer)
    @Synchronized fun remove(key: String) = save(all().filter { it.key != key })

    private fun save(list: List<Viewer>) {
        val json = JSONArray(list.map { JSONObject().put("key", it.key).put("name", it.name).put("seen", it.lastSeen).put("room", it.room) })
        prefs.edit().putString("list", json.toString()).commit()
    }
}

/** One open invitation at a time: usable once, for five minutes, and only in memory. */
object Pairing {
    const val LIFETIME_MS = 5 * 60_000L
    /** Called when a link goes out or is used up, on whichever thread did it. */
    @Volatile var onChange: (() -> Unit)? = null

    @Synchronized fun left(now: Long) = if (secret == null) 0 else maxOf(0, expires - now)

    private var secret: ByteArray? = null
    private var expires = 0L

    /** Where whoever holds the link meets this device. */
    @Synchronized fun room(now: Long) = secret?.takeIf { now <= expires }?.let { Room.of(it) }

    /** What the QR code holds. */
    fun link(now: Long) = "${BuildConfig.PAGE}#${Identity.id}.${open(now)}"

    fun open(now: Long): String {
        val fresh = ByteArray(16).also { SecureRandom().nextBytes(it) }
        synchronized(this) { secret = fresh; expires = now + LIFETIME_MS }
        onChange?.invoke()
        return Protocol.b64(fresh)
    }

    /** Uses the link up, and gives the room its viewer keeps. */
    fun redeem(proof: String, hostNonce: String, viewerKey: String, now: Long) =
        check(proof, hostNonce, viewerKey, now).also { if (it != null) onChange?.invoke() }

    @Synchronized private fun check(proof: String, hostNonce: String, viewerKey: String, now: Long): Room? {
        val current = secret ?: return null
        if (now > expires) return null.also { secret = null }
        val given = runCatching { Protocol.unb64(proof) }.getOrNull() ?: return null
        val valid = MessageDigest.isEqual(Protocol.pairProof(current, hostNonce, viewerKey), given)
        if (!valid) return null
        secret = null
        return Room.of(current, viewerKey)
    }
}

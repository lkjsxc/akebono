package com.lkjsxc.akebono

import android.content.Context
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * A relay for the picture, for networks that allow no direct connection. akebono runs none: whoever wants one enters their own, either a
 * TURN address with its shared secret (relay/ in this repository, or coturn with use-auth-secret) or the ID and token of a Cloudflare
 * TURN key. The secret stays here; each connection gets a name and password that expire.
 */
class OwnRelay(context: Context) {
    companion object {
        /** These learn both ends' addresses, never the content. */
        private val STUN = listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")
        private const val TTL = 12 * 3600L
        private val http by lazy { OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build() }

        fun accepts(address: String) = isTurn(address) || isCloudflare(address)
        private fun isTurn(address: String) = Regex("turns?:[^\\s/?]+(\\?transport=(udp|tcp))?").matches(address)
        private fun isCloudflare(address: String) = Regex("[0-9a-f]{32}").matches(address)

        /** The scheme coturn calls use-auth-secret. */
        fun turn(address: String, secret: String, now: Long, name: String): JSONObject {
            val user = "${now / 1000 + TTL}:$name"
            val password = Mac.getInstance("HmacSHA1").run { init(SecretKeySpec(secret.toByteArray(), "HmacSHA1")); doFinal(user.toByteArray()) }
            val urls = if ("?" in address) listOf(address) else listOf(address, "$address?transport=tcp")
            return JSONObject().put("urls", JSONArray(urls)).put("username", user).put("credential", Base64.getEncoder().encodeToString(password))
        }
    }

    private val saved = context.getSharedPreferences("relay", Context.MODE_PRIVATE)
    val address: String get() = saved.getString("address", "")!!
    private val secret: String get() = saved.getString("secret", "")!!

    fun set(address: String, secret: String) = saved.edit().putString("address", address).putString("secret", secret).apply()

    /** Gives the servers for this end and for the viewer, on any thread. If Cloudflare does not answer, the connection is tried without a relay. */
    fun servers(done: (JSONArray, JSONArray) -> Unit) {
        val plain = { JSONArray().put(JSONObject().put("urls", JSONArray(STUN))) }
        val address = address
        when {
            isTurn(address) -> {
                // A relay limits what one name may use, so each end has its own.
                val own = { plain().put(turn(address, secret, System.currentTimeMillis(), Nostr.hex(ByteArray(8).also { SecureRandom().nextBytes(it) }))) }
                done(own(), own())
            }
            isCloudflare(address) -> http.newCall(Request.Builder()
                .url("https://rtc.live.cloudflare.com/v1/turn/keys/$address/credentials/generate-ice-servers")
                .header("Authorization", "Bearer $secret")
                .post("""{"ttl":$TTL}""".toRequestBody("application/json".toMediaType())).build(),
            ).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = plain().let { done(it, it) }
                override fun onResponse(call: Call, response: Response) =
                    response.use { r -> runCatching { JSONObject(r.body!!.string()).getJSONArray("iceServers") }.getOrElse { plain() } }.let { done(it, it) }
            })
            else -> plain().let { done(it, it) }
        }
    }
}

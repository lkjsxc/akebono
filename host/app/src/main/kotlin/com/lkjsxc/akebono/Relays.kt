package com.lkjsxc.akebono

import android.os.Handler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Keeps this device reachable without a server of our own, through a few public Nostr relays; web/relays.js is the other end.
 * They pass on short sealed messages to whoever listens for a topic, and are strangers: nothing here is believed because a relay says so.
 * Every callback runs on [handler].
 */
class Relays(private val handler: Handler, private val listener: Listener) {
    interface Listener {
        fun onReachable(reachable: Boolean)
        fun onSealed(topic: String, content: String)
    }

    companion object {
        /** The viewer page connects to all of these, so any of them will do here. In both lists, add at the end and remove late. */
        val KNOWN: List<String> = BuildConfig.RELAYS.split(",")
        /** Enough that one may fail, few enough for a battery. */
        private const val AT_ONCE = 3
        private const val HOUR = 3_600_000L
    }

    private inner class Relay(val url: String) : WebSocketListener() {
        var socket: WebSocket? = null
        var ready = false
        var failures = 0
        var notBefore = 0L

        fun open() { socket = http.newWebSocket(Request.Builder().url(url).build(), this) }
        fun listen() {
            if (topics.isEmpty()) { socket?.send("""["CLOSE","a"]"""); ready = true }
            else socket?.send(JSONArray(listOf("REQ", "a", JSONObject().put("kinds", JSONArray(listOf(Nostr.KIND)))
                .put("#x", JSONArray(topics)).put("limit", 0))).toString())
        }
        /** This relay does not serve us; the next in the list takes its place. */
        fun leave() { failures = 20; socket?.cancel() }

        private fun mine(which: WebSocket, action: () -> Unit) { handler.post { if (which === socket && !closed) action() } }
        override fun onOpen(webSocket: WebSocket, response: Response) = mine(webSocket) { listen(); changed() }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length < 100_000) mine(webSocket) { runCatching { receive(this, JSONArray(text)) } }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(webSocket)
        private fun lost(which: WebSocket) = mine(which) {
            socket = null
            ready = false
            notBefore = System.currentTimeMillis() + minOf(HOUR, 1000L shl minOf(failures++, 12))
            changed()
            fill()
        }
    }

    private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).build()
    private val all = KNOWN.map(::Relay)
    private var topics = emptyList<String>()
    private val seen = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Unit>) = size > 512
    }
    private val signer by lazy { Nostr.Signer() }
    private var reachable = false
    private var closed = false
    private val fill = Runnable { fill() }

    fun fill() {
        handler.removeCallbacks(fill)
        if (closed) return
        val now = System.currentTimeMillis()
        val idle = all.filter { it.socket == null }.sortedBy { it.failures }
        idle.filter { it.notBefore <= now }.take(AT_ONCE - (all.size - idle.size)).forEach { it.open() }
        if (all.count { it.socket != null } < AT_ONCE) all.filter { it.socket == null }.minOfOrNull { it.notBefore }
            ?.let { handler.postDelayed(fill, maxOf(500, it - now)) }
    }

    /** The network changed: do not sit out the wait. */
    fun hurry() { all.forEach { it.notBefore = 0; it.failures = 0 }; fill() }

    fun listen(to: List<String>) {
        if (to == topics) return
        topics = to
        all.forEach { if (it.socket != null) it.listen() }
    }

    fun publish(topic: String, content: String) {
        val event = signer.event(topic, content, System.currentTimeMillis() / 1000)
        all.forEach { it.socket?.send(event) }
    }

    private fun receive(relay: Relay, message: JSONArray) {
        when (message.getString(0)) {
            "EOSE" -> { relay.ready = true; relay.failures = 0; changed() }
            "EVENT" -> {
                val event = message.getJSONObject(2)
                if (seen.put(event.getString("id"), Unit) != null) return
                val tags = event.getJSONArray("tags")
                val topic = (0 until tags.length()).map(tags::getJSONArray).firstOrNull { it.optString(0) == "x" }?.optString(1) ?: return
                if (topic in topics) listener.onSealed(topic, event.getString("content"))
            }
            "CLOSED" -> relay.leave()
            "OK" -> if (!message.getBoolean(2) && !message.optString(3).startsWith("rate-limited") && !message.optString(3).startsWith("duplicate")) relay.leave()
        }
    }

    private fun changed() {
        val now = all.any { it.socket != null && it.ready }
        if (now != reachable) { reachable = now; listener.onReachable(now) }
    }

    fun close() {
        closed = true
        handler.removeCallbacks(fill)
        all.forEach { it.socket?.close(1000, null) }
        http.dispatcher.executorService.shutdown()
    }
}

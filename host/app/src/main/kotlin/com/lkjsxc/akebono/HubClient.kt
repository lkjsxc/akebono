package com.lkjsxc.akebono

import android.os.Handler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Keeps this device reachable. Every callback runs on [handler]. */
class HubClient(private val handler: Handler, private val listener: Listener) {
    interface Listener {
        /** Adds who may reach this device: the paired keys, and for how long a pairing link is out. */
        fun admission(message: JSONObject): JSONObject
        fun onReachable(reachable: Boolean)
        fun onMessage(message: JSONObject)
    }

    private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var retry = 0
    private var closed = false
    private val connect = Runnable { open() }

    fun open() {
        handler.removeCallbacks(connect)
        if (closed || socket != null) return
        socket = http.newWebSocket(Request.Builder().url("${BuildConfig.SERVER}/ws").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                handler.post { if (webSocket === socket) receive(JSONObject(text)) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(webSocket)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)
        })
    }

    /** The network changed: do not sit out the wait. */
    fun hurry() { retry = 0; if (socket == null) open() }

    private fun receive(message: JSONObject) {
        when (message.getString("t")) {
            "nonce" -> send(
                listener.admission(JSONObject()).put("t", "host").put("join", BuildConfig.JOIN).put("key", Protocol.b64(Identity.spki))
                    .put("sig", Protocol.b64(Identity.sign(Protocol.hostProof(message.getString("nonce"))))),
            )
            "ready" -> { retry = 0; listener.onReachable(true) }
            else -> listener.onMessage(message)
        }
    }

    private fun lost(which: WebSocket) {
        handler.post {
            if (which !== socket) return@post
            socket = null
            listener.onReachable(false)
            if (!closed) handler.postDelayed(connect, minOf(60_000L, 1000L shl minOf(retry++, 6)))
        }
    }

    fun admit() = send(listener.admission(JSONObject()).put("t", "admit"))

    fun send(message: JSONObject) { socket?.send(message.toString()) }

    fun close() {
        closed = true
        handler.removeCallbacks(connect)
        socket?.close(1000, null)
        socket = null
        http.dispatcher.executorService.shutdown()
    }
}

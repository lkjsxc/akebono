package com.lkjsxc.akebono.moonlight

import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.Semaphore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.concurrent.thread

internal fun InputStream.readLineOrNull(limit: Int = 16_384): String? {
    val line = StringBuilder()
    while (true) {
        val c = read()
        if (c < 0) return null
        if (c == '\n'.code) return line.toString().trimEnd('\r')
        if (line.length >= limit) throw java.io.IOException("line too long")
        line.append(c.toChar())
    }
}

/** Accepts connections from whom [allows] lets in and hands each to its own short-lived thread. */
internal class Listener(
    private val socket: ServerSocket, name: String, private val allows: (InetAddress) -> Boolean, private val handle: (Socket) -> Unit,
) : AutoCloseable {
    private val room = Semaphore(24)
    init {
        thread(name = name, isDaemon = true) {
            while (!socket.isClosed) {
                val peer = runCatching { socket.accept() }.getOrNull() ?: continue
                if (!runCatching { allows(peer.inetAddress) }.getOrDefault(false)) { runCatching { peer.close() }; Log.info("$name: not from this network"); continue }
                if (!room.tryAcquire()) { peer.close(); continue }
                thread(name = "$name-peer", isDaemon = true) {
                    try { peer.soTimeout = 15_000; peer.tcpNoDelay = true; handle(peer) }
                    catch (e: Exception) { Log.info("$name: ${e.message}") }
                    finally { runCatching { peer.close() }; room.release() }
                }
            }
        }
    }
    override fun close() = socket.close()
}

/** [host] is the address the client typed or found, without its port. */
internal class Request(val path: String, val query: Map<String, String>, val host: String?, val peer: Socket)
internal class Reply(val status: Int, val body: ByteArray, val type: String = "application/xml")

internal object Web {
    fun plain(at: InetSocketAddress, allows: (InetAddress) -> Boolean, answer: (Request) -> Reply) =
        Listener(ServerSocket().apply { reuseAddress = true; bind(at) }, "http", allows) { serve(it, answer) }

    /** Asks for the client's certificate but leaves the decision to [answer], so that a stranger gets a clear refusal. */
    fun secure(at: InetSocketAddress, identity: Identity, allows: (InetAddress) -> Boolean, answer: (Request) -> Reply): Listener {
        val password = CharArray(0)
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("host", identity.key, password, arrayOf(identity.certificate))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
        val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, arrayOf(AskOnly), null) }
        val socket = (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            wantClientAuth = true
            reuseAddress = true
            bind(at)
        }
        return Listener(socket, "https", allows) { serve(it, answer) }
    }

    private fun serve(peer: Socket, answer: (Request) -> Reply) {
        val input = peer.getInputStream().buffered()
        val request = input.readLineOrNull()?.split(' ') ?: return
        val headers = generateSequence { input.readLineOrNull()?.takeIf(String::isNotEmpty) }.take(64).toList()
        val host = headers.firstOrNull { it.startsWith("host:", ignoreCase = true) }?.substring(5)?.trim()
            ?.replace(Regex(":\\d+$"), "")?.takeIf { it.matches(Regex("[A-Za-z0-9.\\-]+|\\[[0-9A-Fa-f:.%]+]")) }
        val target = request.getOrElse(1) { "/" }
        val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val reply = if (request[0] == "GET") answer(Request(target.substringBefore('?'), query, host, peer)) else Reply(405, ByteArray(0))
        val head = "HTTP/1.1 ${reply.status} ${if (reply.status == 200) "OK" else "Refused"}\r\nContent-Type: ${reply.type}\r\n" +
            "Content-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n"
        peer.getOutputStream().apply { write(head.toByteArray() + reply.body); flush() }
    }

    fun clientCertificate(peer: Socket) =
        runCatching { (peer as SSLSocket).session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()

    fun xml(status: Int, vararg elements: Pair<String, Any>, message: String? = null, raw: String = ""): Reply {
        fun safe(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        val note = message?.let { " status_message=\"${safe(it)}\"" } ?: ""
        val body = elements.joinToString("") { (name, value) -> "<$name>${safe(value.toString())}</$name>" }
        // The status belongs in the document: clients read it there.
        return Reply(200, "<?xml version=\"1.0\" encoding=\"utf-8\"?><root status_code=\"$status\"$note>$body$raw</root>".toByteArray())
    }

    /** TLS already proves that the peer holds the certificate's key; who it is gets checked per request. */
    private object AskOnly : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {}
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) {}
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = throw java.security.cert.CertificateException()
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = checkServerTrusted(chain, type)
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = checkServerTrusted(chain, type)
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}

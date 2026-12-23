package com.lkjsxc.akebono.moonlight

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import kotlin.concurrent.thread

/** Moonlight finds everything from the HTTP port; the rest keep their usual distances from it. */
class Ports(val http: Int = 47989, val bind: InetAddress? = null) {
    val https = http - 5
    val video = http + 9
    val control = http + 10
    val audio = http + 11
    val rtsp = http + 21
    fun at(port: Int) = InetSocketAddress(bind, port)
}

/** Lets paired, unmodified Moonlight clients see, hear and control this device. */
class MoonlightHost(
    private val name: String,
    private val store: Store,
    private val owner: Owner,
    private val picture: Picture,
    private val sound: Sound?,
    private val controls: Controls,
    private val ports: Ports = Ports(),
) : AutoCloseable {
    private val identity = Identity.of(store)
    private val pairing = Pairing(identity, owner, ::trust)
    private val listeners = listOf(
        Web.plain(ports.at(ports.http), ::nearby, ::plain),
        Web.secure(ports.at(ports.https), identity, ::nearby, ::secure),
        Listener(ServerSocket().apply { reuseAddress = true; bind(ports.at(ports.rtsp)) }, "rtsp", ::nearby, ::rtsp),
    )
    @Volatile private var session: Session? = null
    @Volatile private var closed = false
    private var announced = emptyMap<String, String>()

    private fun nearby(peer: InetAddress) = Nearby.allows(peer, owner.mobileInterfaces())

    private fun trust(certificate: X509Certificate) {
        val client = PairedClient(certificate.encoded, System.currentTimeMillis())
        synchronized(store) { store.saveClients(store.clients().filterNot { it.certificate.contentEquals(client.certificate) } + client) }
        owner.onPaired(client)
    }

    private fun knows(client: PairedClient) = store.clients().any { it.certificate.contentEquals(client.certificate) }

    /** From its return on, nothing this client sends has an effect; its stream ends a moment later. Safe on any thread. */
    fun forget(client: PairedClient) {
        synchronized(store) { store.saveClients(store.clients().filterNot { it.certificate.contentEquals(client.certificate) }) }
        // A launch that is still under way looks at the store again once it has a session.
        session?.takeIf { it.client.certificate.contentEquals(client.certificate) }?.muted = true
        thread(name = "ml-forget") { endStream(client) }
    }

    /** Ends the stream, if there is one, but keeps the client paired. Not on the main thread. */
    @Synchronized fun endStream() { session?.end() }

    @Synchronized private fun endStream(of: PairedClient) { session?.takeIf { it.client.certificate.contentEquals(of.certificate) }?.end() }

    private fun plain(request: Request) = when (request.path) {
        "/serverinfo" -> about(request.peer, paired = false)
        "/pair" -> pairing.handle(request.query, request.peer.inetAddress.hostAddress!!)
            ?.let { Web.xml(200, "paired" to 1, *it.toList().toTypedArray()) } ?: Web.xml(400, "paired" to 0, message = "Pairing failed")
        else -> Web.xml(404, message = "Not found")
    }

    private fun secure(request: Request): Reply {
        val certificate = Web.clientCertificate(request.peer)?.encoded
        val client = store.clients().find { it.certificate.contentEquals(certificate) }
            ?: return Web.xml(401, message = "This device is not paired").also { Log.info("https: refused an unpaired client") }
        return when (request.path) {
            "/serverinfo" -> about(request.peer, paired = true)
            "/pair" -> Web.xml(200, "paired" to 1)
            "/applist" -> Web.xml(200, raw = "<App><IsHdrSupported>0</IsHdrSupported><AppTitle>$SCREEN</AppTitle><ID>1</ID></App>")
            "/launch", "/resume" -> launch(request, client)
            "/cancel" -> { session?.end(); Web.xml(200, "cancel" to 1) }
            else -> Web.xml(404, message = "Not found")
        }
    }

    private fun about(peer: Socket, paired: Boolean): Reply {
        val busy = session != null
        return Web.xml(
            200, "hostname" to name, "appversion" to "7.1.431.-1", "GfeVersion" to "3.23.0.74", "uniqueid" to store.hostId(),
            "MaxLumaPixelsHEVC" to 0, "ServerCodecModeSupport" to 1, "HttpsPort" to ports.https, "ExternalPort" to ports.http,
            "mac" to "00:00:00:00:00:00", "LocalIP" to peer.localAddress.hostAddress!!, "PairStatus" to if (paired) 1 else 0,
            "currentgame" to if (busy) 1 else 0, "state" to if (busy) "SUNSHINE_SERVER_BUSY" else "SUNSHINE_SERVER_FREE",
        )
    }

    @Synchronized private fun launch(request: Request, client: PairedClient): Reply {
        val (query, peer) = request.query to request.peer
        val key = runCatching { Crypto.unhex(query.getValue("rikey")) }.getOrNull()?.takeIf { it.size == 16 }
        val keyId = query["rikeyid"]?.toLongOrNull()?.toInt()
        if (key == null || keyId == null) return Web.xml(400, message = "No session key")
        session?.let {
            if (!it.client.certificate.contentEquals(client.certificate)) return Web.xml(503, message = "Another device is connected")
            it.end()
        }
        owner.refusal()?.let { return Web.xml(503, message = it) }
        announced = emptyMap()
        session = Session(client, peer.inetAddress, key, keyId, ports, picture, sound, controls) { gone ->
            if (session === gone) { session = null; owner.onStreaming(null) }
        }
        if (closed || !knows(client)) { session?.end(); return Web.xml(401, message = "This device is not paired") }
        owner.onStreaming(client)
        // The address the client itself used, so that a forwarded connection stays on its own path.
        val url = "rtsp://${request.host ?: peer.localAddress.hostAddress}:${ports.rtsp}"
        return Web.xml(200, "sessionUrl0" to url, (if (request.path == "/launch") "gamesession" else "resume") to 1)
    }

    private fun rtsp(peer: Socket) {
        val input = peer.getInputStream().buffered()
        val (verb, target) = (input.readLineOrNull() ?: return).split(' ').let { it[0] to it.getOrElse(1) { "" } }
        val headers = generateSequence { input.readLineOrNull()?.takeIf(String::isNotEmpty) }.take(64)
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray((headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 65_536))
        java.io.DataInputStream(input).readFully(body)
        val current = session?.takeIf { it.isFrom(peer.inetAddress) }
        val extra = LinkedHashMap<String, String>()
        var text = ""
        var status = "200 OK"
        when {
            current == null -> status = "401 Unauthorized"
            verb == "OPTIONS" -> Unit
            verb == "DESCRIBE" -> text = "a=fmtp:97 surround-params=21101\r\na=x-ss-general.featureFlags: 1\r\n"
            verb == "SETUP" -> {
                extra["Session"] = "akebono;timeout = 90"
                when {
                    "audio" in target -> { extra["Transport"] = "server_port=${ports.audio}"; extra["X-SS-Ping-Payload"] = current.pingWord }
                    "video" in target -> { extra["Transport"] = "server_port=${ports.video}"; extra["X-SS-Ping-Payload"] = current.pingWord }
                    "control" in target -> { extra["Transport"] = "server_port=${ports.control}"; extra["X-SS-Connect-Data"] = "${current.connectNumber}" }
                    else -> status = "404 Not Found"
                }
            }
            verb == "ANNOUNCE" -> announced = String(body).lines().filter { it.startsWith("a=") }
                .associate { it.drop(2).substringBefore(':').trim() to it.substringAfter(':').trim() }
            verb == "PLAY" -> current.play(announced)
            else -> status = "501 Not Implemented"
        }
        val head = "RTSP/1.0 $status\r\nCSeq: ${headers["cseq"] ?: 0}\r\n" + extra.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
        peer.getOutputStream().apply { write((head + "\r\n" + text).toByteArray()); flush() }
    }

    override fun close() { closed = true; listeners.forEach { it.close() }; endStream() }

    companion object { const val SCREEN = "Screen" }
}

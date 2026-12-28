package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.ActionOrder
import com.lkjsxc.akebono.media.Ceiling
import com.lkjsxc.akebono.media.Codecs
import com.lkjsxc.akebono.media.MediaTiming
import com.lkjsxc.akebono.media.Quality
import com.lkjsxc.akebono.media.Pace
import com.lkjsxc.akebono.media.Speed
import com.lkjsxc.akebono.media.Waits
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * One viewer. No peer connection exists, and no address of this phone is sent,
 * until the viewer has proved its key and is paired. Runs on the service handler.
 * [room] is where it was heard, and [owner] the only viewer that room is for, or null for the pairing link's.
 */
class Session(val peer: String, val room: Room, val owner: String?, private val host: Host) {
    interface Host {
        val factory: PeerConnectionFactory
        val video: VideoTrack
        val audio: AudioTrack
        /** Codecs this device encodes in hardware. */
        val hardware: List<String>
        val quality: Quality
        /** Whether the network in use may cost its owner money by the byte. */
        val metered: Boolean
        fun post(action: () -> Unit)
        fun send(session: Session, body: JSONObject)
        /** This viewer has proved itself: asks for the servers its connection may use, for [servers]. */
        fun vouch(session: Session)
        /** Pairs, or gives a viewer already paired its new room. */
        fun pair(session: Session, room: Room)
        fun isPaired(key: String): Boolean
        /** Asks the person holding the phone. */
        fun askToPair(session: Session, name: String, answer: (Boolean) -> Unit)
        fun onLive(session: Session)
        fun onInput(session: Session, message: JSONObject)
        fun end(session: Session)
    }

    var viewerKey = ""; private set
    var name = ""; private set
    var live = false; private set
    private var ended = false
    private var ice: JSONArray? = null
    private var allowed: String? = null
    private val hostNonce = Protocol.b64(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private var viewerNonce = ""
    private var asked = false
    private var connection: PeerConnection? = null
    private var actions: DataChannel? = null
    private val order = ActionOrder()
    private val waiting = AtomicInteger()
    private val early = mutableListOf<IceCandidate>()
    private var offered = false

    fun receive(body: JSONObject) {
        when (body.optString("k")) {
            // Said again while our reply is on its way or lost.
            "hello" -> if (viewerKey.isEmpty() || (!asked && viewerKey == body.optString("key") && viewerNonce == body.optString("nonce"))) challenge(body)
            "bye" -> if (!live) host.end(this)
            "offer" -> if (!asked) { asked = true; consider(body) }
            "ice" -> body.optJSONObject("c")?.let {
                val candidate = IceCandidate(it.optString("sdpMid"), it.optInt("sdpMLineIndex"), it.optString("candidate"))
                // WebRTC drops an address that comes before the offer has been taken in.
                if (offered) connection?.addIceCandidate(candidate) else if (early.size < 64) early += candidate
            }
        }
    }

    private fun challenge(body: JSONObject) {
        viewerKey = body.getString("key")
        if (owner != null && viewerKey != owner) return host.end(this)
        viewerNonce = body.getString("nonce")
        host.send(this, JSONObject().put("k", "challenge").put("key", Protocol.b64(Identity.spki)).put("nonce", hostNonce)
            .put("sig", signed(Protocol.challenge(viewerNonce, hostNonce, viewerKey)))
            .put("hold", host.quality.hold)) // Now, because it shapes the viewer's offer.
    }

    private fun signed(text: String) = Protocol.b64(Protocol.derToRaw(Identity.sign(text)))

    private fun consider(body: JSONObject) {
        val sdp = body.getString("sdp")
        name = body.optString("name").filter { !it.isISOControl() }.take(40)
        if (viewerKey.isEmpty() || !Identity.verify(viewerKey, Protocol.offer(hostNonce, viewerNonce, Identity.id, sdp), body.getString("sig"))) {
            return refuse("proof")
        }
        val paired = host.isPaired(viewerKey)
        if (owner != null) {
            if (!paired) return refuse("unpaired")
            host.vouch(this)
            return allow(sdp)
        }
        val kept = Pairing.redeem(body.optString("pair"), hostNonce, viewerKey, System.currentTimeMillis()) ?: return refuse("expired")
        host.vouch(this)
        if (paired) { host.pair(this, kept); return allow(sdp) }
        host.send(this, JSONObject().put("k", "wait"))
        host.askToPair(this, name) { yes -> if (yes) { host.pair(this, kept); allow(sdp) } else refuse("declined") }
    }

    fun refuse(why: String) {
        host.send(this, JSONObject().put("k", "refused").put("why", why))
        host.end(this)
    }

    private fun allow(sdp: String) { allowed = sdp; begin() }

    fun servers(ours: JSONArray, theirs: JSONArray) {
        if (ice != null || ended) return
        ice = ours
        val text = theirs.toString()
        host.send(this, JSONObject().put("k", "servers").put("ice", text).put("sig", signed(Protocol.servers(viewerNonce, hostNonce, viewerKey, text))))
        begin()
    }

    /** Once both the person's answer and the servers are here, in either order. */
    private fun begin() {
        val ice = ice ?: return
        val sdp = allowed ?: return
        if (ended || connection != null) return
        val servers = (0 until ice.length()).map { ice.getJSONObject(it) }.map { entry ->
            val urls = entry.getJSONArray("urls")
            PeerConnection.IceServer.builder((0 until urls.length()).map(urls::getString))
                .setUsername(entry.optString("username")).setPassword(entry.optString("credential")).createIceServer()
        }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val pc = host.factory.createPeerConnection(config, Observer()) ?: return refuse("failed")
        connection = pc
        pc.setRemoteDescription(Sdp({
            val sender = pc.addTrack(host.video, listOf("akebono"))
            this.sender = sender
            pc.addTrack(host.audio, listOf("akebono"))
            sender.parameters = sender.parameters.apply {
                degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                }
            limit(ceiling.mbps)
            offered = true
            early.forEach(pc::addIceCandidate)
            early.clear()
            pc.createAnswer(Sdp({}) { answer ->
                pc.setLocalDescription(Sdp({
                    host.send(this@Session, JSONObject().put("k", "answer").put("sdp", answer.description)
                        .put("sig", signed(Protocol.answer(viewerNonce, hostNonce, viewerKey, answer.description))))
                }), answer)
            }, MediaConstraints())
        }), SessionDescription(SessionDescription.Type.OFFER, Codecs.prefer(sdp, if (host.quality.h264Only == 1) host.hardware - "H265" else host.hardware)))
    }

    /** Runs its results on the service handler and ends the session on failure. */
    private inner class Sdp(val set: () -> Unit, val created: (SessionDescription) -> Unit = {}) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = host.post { if (!ended) created(description) }
        override fun onSetSuccess() = host.post { if (!ended) set() }
        override fun onCreateFailure(error: String) = host.post { refuse("failed") }
        override fun onSetFailure(error: String) = host.post { refuse("failed") }
    }

    private inner class Observer : PeerConnection.Observer {
        override fun onIceCandidate(c: IceCandidate) = host.post {
            if (!ended) host.send(this@Session, JSONObject().put("k", "ice").put("c", JSONObject()
                .put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex)))
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = host.post {
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> if (!live && !ended) { live = true; since = System.nanoTime(); Waits.clear(); host.onLive(this@Session) }
                PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> host.end(this@Session)
                else -> {}
            }
        }
        override fun onDataChannel(channel: DataChannel) {
            channel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previous: Long) {}
                // A page that closes or reloads says so here at once; the connection itself would seem alive for another 15 seconds.
                override fun onStateChange() {
                    if (channel.state() == DataChannel.State.CLOSED) host.post { if (actions === channel && !ended) host.end(this@Session) }
                }
                override fun onMessage(buffer: DataChannel.Buffer) {
                    val received = System.nanoTime()
                    val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                    val packet = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: return
                    val copy = packet.optString("k") == "copy"
                    val message = if (copy) packet.optJSONObject("action") ?: return else packet
                    // The rest of a flood is lost, so that ending this session never waits long behind it.
                    if (waiting.incrementAndGet() > 1000) { waiting.decrementAndGet(); return }
                    host.post {
                        waiting.decrementAndGet()
                        if (!live) return@post
                        val kind = message.optString("k")
                        if (kind == "timing") {
                            timing(message.optInt("seq"), received)
                            return@post
                        }
                        if (kind == "seen") { speed.seen(message); ceiling.missed(message.optLong("lost")); return@post }
                        if (copy && kind != "d" && kind != "u" && kind != "x") return@post
                        if (!order.accept(message.optLong("order"), copy)) return@post
                        if (kind == "d" && MediaTiming.testing) {
                            MediaTiming.down(this@Session, message.optInt("i"), received)
                        }
                        host.onInput(this@Session, message)
                    }
                }
            })
            if (channel.label() == "act") host.post {
                if (actions == null && !ended) { actions = channel; if (live) host.onLive(this@Session) }
            }
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
    }

    private val timingOrigin = System.nanoTime()
    private var collecting = false

    private fun timing(seq: Int, received: Long) {
        if (!MediaTiming.testing || collecting) return
        collecting = true
        val reply = JSONObject().put("k", "timing").put("seq", seq).put("tap", MediaTiming.sample(this, timingOrigin))
            .put("enteredMs", (received - timingOrigin) / 1e6)
        connection?.getStats { stats ->
            val video = MediaTiming.outbound(stats)
            host.post {
                collecting = false
                if (live && MediaTiming.testing) tell(reply.put("video", video)
                    .put("leftMs", (System.nanoTime() - timingOrigin) / 1e6))
            }
        }
    }

    val speed = Speed()

    /** [captured] is how the pictures came from the screen in the last second, and [past] how many in each of the seconds up to it. */
    fun measure(captured: Pace.Sample? = null, past: List<Int> = emptyList()) {
        connection?.getStats { stats -> Speed.reading(stats)?.let { host.post { if (live) {
            speed.add(it, captured); hurry(it); allow(it)
            speed.flow?.let { flow -> tell(flow.put("most", host.quality.fps).put("past", JSONArray(past))) }
        } } } }
    }

    private var since = 0L
    private var hurried = false
    private var sender: RtpSender? = null
    private var ceiling = Ceiling(host.quality.mbps)
    private var current = 0.0

    /** Uses the settings as they are now. */
    fun tune() {
        ceiling = Ceiling(host.quality.mbps)
        limit(ceiling.mbps)
    }

    private fun allow(now: Speed.Reading) {
        val next = ceiling.next(now, !host.metered && !now.relayed)
        if (kotlin.math.abs(next - current) > .1) limit(next)
    }

    private fun limit(mbps: Double) {
        current = mbps
        val bits = (mbps * 1e6).toInt()
        sender?.let { it.parameters = it.parameters.apply { encodings.forEach { e -> e.maxBitrateBps = bits; e.maxFramerate = host.quality.fps } } }
        connection?.setBitrate(null, null, bits + SOUND)
    }

    /**
     * WebRTC begins with a small, coarse picture and takes 20 seconds to find out what a home network carries. A viewer this near gets the full
     * picture at once. For a far one the same start would fill the line's buffer: on 8 Mbit/s the picture came four seconds late
     * (tools/game.mjs through tools/shape.py).
     */
    private fun hurry(now: Speed.Reading) {
        val age = (System.nanoTime() - since) / 1e9
        // WebRTC's own first tests end within half a second, and would undo this.
        if (hurried || host.metered || now.relayed || (now.roundTripMs ?: return) > 10 || age !in .6..5.0) return
        hurried = true
        val bits = (ceiling.mbps * 1e6).toInt()
        connection?.setBitrate(null, minOf(bits, 25_000_000), bits + SOUND)
        // The picture was made small for the slow beginning and would grow in steps, for five seconds and more. A change of this forgets that.
        for (way in listOf(RtpParameters.DegradationPreference.DISABLED, RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE)) {
            sender?.let { it.parameters = it.parameters.apply { degradationPreference = way } }
        }
    }

    fun tell(message: JSONObject) {
        val channel = actions ?: return
        if (channel.state() == DataChannel.State.OPEN) {
            channel.send(DataChannel.Buffer(ByteBuffer.wrap(message.toString().toByteArray()), false))
        }
    }

    /** From here on nothing this viewer has sent, or still sends, has any effect. */
    fun end() {
        ended = true
        live = false
    }

    fun close() {
        end()
        actions = null
        sender = null
        connection?.dispose()
        connection = null
    }

    private companion object {
        /** Room for the sound beside the picture, in bits a second. */
        const val SOUND = 1_000_000
    }
}

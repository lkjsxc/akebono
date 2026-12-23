package com.lkjsxc.akebono.moonlight

/** What the client asked for when it started the stream. */
data class PictureRequest(val width: Int, val height: Int, val fps: Int, val kbps: Int)

/** Encoded screen. [start] may be called again after [stop]. */
interface Picture {
    /** Sends one H.264 Annex B access unit per call; a key frame carries its SPS and PPS. */
    fun start(request: PictureRequest, send: (frame: ByteArray, key: Boolean) -> Unit)
    fun requestKeyFrame()
    fun stop()
}

/** 48 kHz stereo sound, interleaved. */
interface Sound {
    fun start()
    /** Blocks until [into] is full; this sets the pace. Returns false when there is no more sound. */
    fun read(into: ShortArray): Boolean
    fun stop()
}

fun interface Controls {
    /** Called on the network thread, in the order the client sent them. */
    fun onInput(event: InputEvent)
}

/** Asks the person at the host. */
interface Owner {
    /** Blocks until the person typed the four digits shown by the client; null refuses. */
    fun askPin(address: String): String?
    /** Why a stream cannot start now, shown by the client; null when it can. */
    fun refusal(): String? = null
    /** Names of the interfaces that lead to a mobile network, whose other users are strangers. Asked for each connection. */
    fun mobileInterfaces(): Set<String> = emptySet()
    fun onPaired(client: PairedClient) {}
    fun onStreaming(client: PairedClient?) {}
}

class PairedClient(val certificate: ByteArray, val pairedAt: Long)

/** Keeps the host's identity and the clients it trusts. */
interface Store {
    /** PKCS#8 key and X.509 certificate, or null on first use. */
    fun loadIdentity(): Pair<ByteArray, ByteArray>?
    fun saveIdentity(key: ByteArray, certificate: ByteArray)
    fun clients(): List<PairedClient>
    fun saveClients(clients: List<PairedClient>)
    fun hostId(): String
}

sealed interface InputEvent {
    data class MouseBy(val dx: Int, val dy: Int) : InputEvent
    /** Position as a share of the picture, 0..1. */
    data class MouseTo(val x: Float, val y: Float) : InputEvent
    data class MouseButton(val button: Int, val down: Boolean) : InputEvent
    /** 120 is one notch; positive is up or right. */
    data class Scroll(val vertical: Int, val horizontal: Int) : InputEvent
    /** [code] is a Windows virtual key code; [modifiers] has shift 1, ctrl 2, alt 4, meta 8. */
    data class Key(val code: Int, val down: Boolean, val modifiers: Int) : InputEvent
    data class Text(val text: String) : InputEvent
    data class Touch(val phase: Phase, val id: Int, val x: Float, val y: Float, val pressure: Float) : InputEvent
    data class Pen(val phase: Phase, val x: Float, val y: Float, val pressure: Float) : InputEvent
    data class Gamepad(val index: Int, val buttons: Int, val leftTrigger: Int, val rightTrigger: Int, val axes: List<Int>) : InputEvent
    /** The client went away: let go of everything held. */
    data object ReleaseAll : InputEvent

    enum class Phase { HOVER, DOWN, UP, MOVE, CANCEL, BUTTON, LEAVE, CANCEL_ALL }
}

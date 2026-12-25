package com.lkjsxc.akebono.media

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.view.Display
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The screen as frames, for WebRTC and any [ScreenSink]. Android allows one virtual display per consent,
 * so all of them share it; it lives as long as the consent does and idles without a surface.
 */
class ScreenSource(
    context: Context,
    private val projection: MediaProjection,
    private val helper: SurfaceTextureHelper,
    private val observer: CapturerObserver,
    /** The longest side the person allows, or 0. */
    private val most: () -> Int,
    /** Whether the encoder keeps up with a picture of this width and height. */
    private val able: (Int, Int) -> Boolean,
) {
    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val density = context.resources.configuration.densityDpi
    private val surface = Surface(helper.surfaceTexture)
    private var virtual: VirtualDisplay? = null
    @Volatile private var active = false
    private val stamps = Stamps()
    private val painted = Painted()
    /** How the pictures come from Android. */
    val pace = Pace()
    private val sinks = CopyOnWriteArraySet<ScreenSink>()

    var size = measure()
        private set

    private fun measure(): Point {
        val real = Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        return PictureSize.of(real.x, real.y, most(), able).let { (x, y) -> Point(x, y) }
    }

    fun start() {
        helper.setTextureSize(size.x, size.y)
        helper.startListening { frame ->
            painted.await(frame)
            if (active) {
                if (MediaTiming.testing) MediaTiming.capture()
                val now = System.nanoTime()
                val time = stamps.next(frame.timestampNs, now)
                pace.add(now)
                observer.onFrameCaptured(if (time == frame.timestampNs) frame else VideoFrame(frame.buffer, frame.rotation, time))
            }
            for (sink in sinks) sink.onFrame(frame)
        }
        virtual = projection.createVirtualDisplay(
            "akebono", size.x, size.y, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, helper.handler,
        )
        observer.onCapturerStarted(true)
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        aim()
    }

    /** Call this and [remove] on the main thread. */
    fun add(sink: ScreenSink) { sinks += sink; aim(); repeatFrame() }
    fun remove(sink: ScreenSink) { sinks -= sink; aim() }

    private fun aim() { virtual?.surface = if (active || sinks.isNotEmpty()) surface else null }

    /** Returns true when the screen turned and the picture has a new shape. */
    fun refreshSize(): Boolean {
        val next = measure()
        if (next == size) return false
        size = next
        helper.setTextureSize(next.x, next.y)
        virtual?.resize(next.x, next.y, density)
        return true
    }

    /** A still screen produces no frames; a new viewer needs one at once. */
    fun repeatFrame() = helper.forceFrame()

    fun stop() {
        active = false
        sinks.clear()
        helper.stopListening()
        helper.handler.post { painted.release() }
        virtual?.release()
        virtual = null
        surface.release()
        observer.onCapturerStopped()
    }
}

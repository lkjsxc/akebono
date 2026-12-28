package com.lkjsxc.akebono.media

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.view.Display
import android.view.Surface
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoProcessor
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The screen as frames, for WebRTC and any [ScreenSink]. Android allows one virtual display per consent,
 * so all of them share it; it lives as long as the consent does and idles without a surface.
 */
class ScreenSource(
    context: Context,
    private val projection: MediaProjection,
    private val helper: SurfaceTextureHelper,
    private val source: VideoSource,
    private val pace: Pace,
    private val quality: Quality,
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
    private val observer = source.capturerObserver
    private var ready = false
    private val lastUpdate = Runnable { if (active) repeatFrame() }
    private val sinks = CopyOnWriteArraySet<ScreenSink>()

    var size = measure()
        private set

    private fun measure(): Point {
        val real = Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        return PictureSize.of(real.x, real.y, quality.side, able).let { (x, y) -> Point(x, y) }
    }

    // VideoProcessor applies WebRTC's own frame selection and crop on this same thread. At 120 Hz for a 60 fps
    // viewer, waiting for the GPU before this decision meant doing twice as many synchronous reads.
    private val chosen = object : VideoProcessor {
        private var output: VideoSink? = null
        override fun setSink(sink: VideoSink?) { output = sink }
        override fun onCapturerStarted(success: Boolean) {}
        override fun onCapturerStopped() {}
        override fun onFrameCaptured(frame: VideoFrame) {
            val start = System.nanoTime()
            painted.await(frame)
            pace.selected(System.nanoTime() - start)
            ready = true
            if (MediaTiming.testing) MediaTiming.capture()
            output?.onFrame(frame)
        }
    }

    fun start() {
        source.setVideoProcessor(chosen)
        helper.setTextureSize(size.x, size.y)
        helper.startListening { frame ->
            helper.handler.removeCallbacks(lastUpdate)
            ready = false
            if (active) {
                val now = System.nanoTime()
                val fresh = pace.begin(frame.buffer, frame.timestampNs, now)
                val time = stamps.next(frame.timestampNs, now)
                observer.onFrameCaptured(if (time == frame.timestampNs) frame else VideoFrame(frame.buffer, frame.rotation, time))
                // A skipped update may be the last before the screen goes still. Try it once if nothing replaces it.
                if (fresh && !ready) {
                    val fps = quality.fps
                    helper.handler.postDelayed(lastUpdate, (999L + fps) / fps)
                }
            }
            for (sink in sinks) {
                if (!ready) { painted.await(frame); ready = true }
                sink.onFrame(frame)
            }
        }
        virtual = projection.createVirtualDisplay(
            "akebono", size.x, size.y, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, helper.handler,
        )
        observer.onCapturerStarted(true)
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        if (value) pace.reset()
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
        helper.handler.removeCallbacks(lastUpdate)
        source.setVideoProcessor(null)
        helper.handler.post { painted.release() }
        virtual?.release()
        virtual = null
        surface.release()
        observer.onCapturerStopped()
    }
}

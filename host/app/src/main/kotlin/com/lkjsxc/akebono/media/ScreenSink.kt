package com.lkjsxc.akebono.media

import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Another reader of the shared screen, beside WebRTC. */
interface ScreenSink {
    /** On the capture thread: do not block it. Retain the frame to keep it; the next one comes only after its release. */
    fun onFrame(frame: VideoFrame)
}

/** Draws every frame into [surface], such as an encoder's input, whole and centred whatever its shape. */
class SurfaceSink(share: EglBase.Context, surface: Surface, private val width: Int, private val height: Int) : ScreenSink {
    private val thread = HandlerThread("akebono-sink").apply { start() }
    private val handler = Handler(thread.looper)
    private var open = true
    private lateinit var egl: EglBase
    private lateinit var drawer: GlRectDrawer
    private lateinit var frames: VideoFrameDrawer

    init {
        handler.post {
            egl = EglBase.create(share, EglBase.CONFIG_RECORDABLE)
            egl.createSurface(surface)
            egl.makeCurrent()
            drawer = GlRectDrawer()
            frames = VideoFrameDrawer()
        }
    }

    override fun onFrame(frame: VideoFrame) {
        frame.retain()
        if (!handler.post { try { if (open) draw(frame) } finally { frame.release() } }) frame.release()
    }

    private fun draw(frame: VideoFrame) {
        val scale = minOf(width.toFloat() / frame.rotatedWidth, height.toFloat() / frame.rotatedHeight)
        val w = (frame.rotatedWidth * scale).toInt()
        val h = (frame.rotatedHeight * scale).toInt()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        frames.drawFrame(frame, drawer, null, (width - w) / 2, (height - h) / 2, w, h)
        egl.swapBuffers(frame.timestampNs)
        GLES20.glFinish() // As for WebRTC's encoder: the frame may be painted over once it is released.
    }

    /** Returns once nothing draws into the surface any more, so that its encoder may go. Remove it from the source first. */
    fun close() {
        val done = CountDownLatch(1)
        handler.post {
            open = false
            frames.release(); drawer.release(); egl.release()
            done.countDown()
        }
        thread.quitSafely()
        done.await(2, TimeUnit.SECONDS)
    }
}

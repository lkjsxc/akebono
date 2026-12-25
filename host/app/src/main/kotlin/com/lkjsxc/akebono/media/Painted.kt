package com.lkjsxc.akebono.media

import android.opengl.GLES20
import org.webrtc.GlRectDrawer
import org.webrtc.RendererCommon
import org.webrtc.VideoFrame
import java.nio.ByteBuffer

/**
 * Waits until Android has painted a picture of the screen. It hands one over while the graphics chip may still be at work on it, with a fence.
 * SurfaceTexture makes only the graphics context that takes the picture wait for that fence, and encoders read it in contexts of their own. With the
 * chip busy, as in a game, they so got what the memory held before, the picture two to four earlier: the viewer saw the game jump back for an instant.
 * One point is drawn from the picture in the waiting context and fetched, which cannot be done before the painting is.
 */
class Painted {
    private val drawer = GlRectDrawer()
    private val point = ByteBuffer.allocateDirect(4)

    /** On the capture thread, whose context took the picture. */
    fun await(frame: VideoFrame) {
        val picture = frame.buffer as? VideoFrame.TextureBuffer ?: return
        val began = System.nanoTime()
        val place = RendererCommon.convertMatrixFromAndroidGraphicsMatrix(picture.transformMatrix)
        drawer.drawOes(picture.textureId, place, 1, 1, 0, 0, 1, 1)
        GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, point)
        Waits.painted.add((System.nanoTime() - began) / 1e6)
    }

    fun release() = drawer.release()
}

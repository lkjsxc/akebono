package com.lkjsxc.akebono.media

import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * For tests on an emulator, whose graphics are never behind: gives the graphics chip work, so that what is drawn next is drawn late, and counts the
 * pictures of the screen that are given back while the chip still has to read them. An emulator paints and reads in one queue, so there the picture
 * stays right all the same; a phone promises no such order.
 */
class Late(private val rounds: Int) {
    private var program = 0
    private var given = 0
    private var early = 0
    private var frame = 0
    private var context: Any? = null
    private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).apply { rewind() }

    /** On the thread and in the context of the drawing to come. Each round is a thousand steps for each of a million points. */
    fun before() {
        val now = EGL14.eglGetCurrentContext()
        if (now != context) { context = now; prepare() }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame)
        GLES20.glViewport(0, 0, SIDE, SIDE)
        GLES20.glUseProgram(program)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, corners)
        repeat(rounds) { GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glFlush()
    }

    /** When the picture is about to be given back. */
    fun after() {
        val display = EGL14.eglGetCurrentDisplay()
        val read = EGL15.eglCreateSync(display, EGL15.EGL_SYNC_FENCE, longArrayOf(EGL14.EGL_NONE.toLong()), 0)
        if (EGL15.eglClientWaitSync(display, read, EGL15.EGL_SYNC_FLUSH_COMMANDS_BIT, 0) == EGL15.EGL_TIMEOUT_EXPIRED) early++
        EGL15.eglDestroySync(display, read)
        if (++given % 50 == 0) Log.i("akebono", "Given back unread: $early of $given")
    }

    private companion object { const val SIDE = 1024 }

    private fun prepare() {
        program = GLES20.glCreateProgram()
        for ((kind, text) in listOf(GLES20.GL_VERTEX_SHADER to "attribute vec4 a;varying vec2 p;void main(){p=a.xy;gl_Position=a;}",
            GLES20.GL_FRAGMENT_SHADER to "precision highp float;varying vec2 p;void main(){vec2 v=p;for(int i=0;i<1000;i++)v=fract(v*1.7+v.yx*v.x+.1);gl_FragColor=vec4(v,0.,1.);}")) {
            val shader = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(shader, text)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glBindAttribLocation(program, 0, "a")
        GLES20.glLinkProgram(program)
        val made = IntArray(2)
        GLES20.glGenTextures(1, made, 0)
        GLES20.glGenFramebuffers(1, made, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, made[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SIDE, SIDE, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        frame = made[1]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, made[0], 0)
    }
}

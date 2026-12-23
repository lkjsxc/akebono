package com.lkjsxc.akebono

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.sin

/**
 * Debug builds only, for moonlight/tools/measure.py: a moving picture on the device's side with the time of each frame as
 * 32 black or white cells, a patch that changes colour when touched, and a tone. --el ahead: how far this clock is ahead, in ms.
 */
class MovingActivity : Activity() {
    private var tone: AudioTrack? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val ahead = intent.getLongExtra("ahead", 0)
        setContentView(object : View(this) {
            val paint = Paint()
            var white = false
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) white = !white
                return true
            }
            override fun onDraw(canvas: Canvas) {
                val unit = width / 1280f
                val now = System.currentTimeMillis() - ahead
                canvas.drawColor(0xFF1F2A44.toInt())
                for (bit in 0 until 32) {
                    paint.color = if (now ushr (31 - bit) and 1L == 1L) Color.WHITE else Color.BLACK
                    canvas.drawRect(bit * 16 * unit, 0f, (bit + 1) * 16 * unit, 40 * unit, paint)
                }
                paint.color = if (white) Color.WHITE else Color.BLACK
                canvas.drawRect(0f, 48 * unit, 512 * unit, 96 * unit, paint)
                paint.color = 0xFFD8432B.toInt()
                canvas.drawCircle((now % 4000) / 4000f * width, height * .65f, 60 * unit, paint)
                invalidate()
            }
        })
        window.insetsController?.hide(WindowInsets.Type.systemBars())
        val rate = 48_000
        val wave = ShortArray(rate * 2) { (sin(2 * PI * (if (it % 2 == 0) 440 else 660) * (it / 2) / rate) * 12_000).toInt().toShort() }
        tone = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(wave.size * 2)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .build().apply { write(wave, 0, wave.size); setLoopPoints(0, rate, -1); play() }
    }

    override fun onDestroy() { super.onDestroy(); tone?.release() }
}
